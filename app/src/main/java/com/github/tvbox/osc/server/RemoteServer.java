package com.github.tvbox.osc.server;

import static com.github.tvbox.osc.util.RegexUtils.getPattern;
import android.annotation.SuppressLint;
import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Environment;
import android.util.Base64;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.event.ServerEvent;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.OkGoHelper;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.github.tvbox.osc.util.Proxy;
import com.orhanobut.hawk.Hawk;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import com.github.tvbox.osc.util.LOG;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import fi.iki.elonen.NanoHTTPD;

/**
 * @author pj567
 * @date :2021/1/5
 * @description:
 */
public class RemoteServer extends NanoHTTPD {
    private Context mContext;
    public static int serverPort = 9978;
    private boolean isStarted = false;
    private DataReceiver mDataReceiver;
    private ArrayList < RequestProcess > getRequestList = new ArrayList < > ();
    private ArrayList < RequestProcess > postRequestList = new ArrayList < > ();
    private static final String PATTERN_ETH_STR = "^eth\\d+$";
    private static final Pattern ETH_PATTERN = Pattern.compile(PATTERN_ETH_STR);
    public static String m3u8Content;
    private static final int MAX_M3U8_ENTRIES = 16;
    private static final java.util.LinkedHashMap<String, String> M3U8_STORE =
            new java.util.LinkedHashMap<String, String>(MAX_M3U8_ENTRIES, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > MAX_M3U8_ENTRIES;
                }
            };
    private static long m3u8Seq = 0;
    public static String vodName;
    public static String artist;

    /** 存入去广告后的 M3U8 并返回唯一 token，消除并发切换时的内容串台。 */
    public static String putM3u8Content(String content) {
        m3u8Content = content;
        if (content == null) return null;
        synchronized (M3U8_STORE) {
            String token = "m" + (++m3u8Seq);
            M3U8_STORE.put(token, content);
            return token;
        }
    }

    public static String getM3u8Content(String token) {
        if (token != null && !token.isEmpty()) {
            synchronized (M3U8_STORE) {
                String found = M3U8_STORE.get(token);
                if (found != null) return found;
            }
        }
        return m3u8Content;
    }

    public RemoteServer(int port, Context context) {
        // 绑定全部网卡，让同一局域网内的手机/电脑可以打开配置页。
        // 访问控制仍由 serve() 里的 isPrivateClient() 把关：只接受回环 / 私有网段 / 链路本地地址。
        super(port);
        mContext = context;
        addGetRequestProcess();
        addPostRequestProcess();
    }

    private void addGetRequestProcess() {
        getRequestList.add(new RawRequestProcess(this.mContext, "/", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/index.html", R.raw.index, NanoHTTPD.MIME_HTML));
        getRequestList.add(new RawRequestProcess(this.mContext, "/style.css", R.raw.style, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/ui.css", R.raw.ui, "text/css"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/jquery.js", R.raw.jquery, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/script.js", R.raw.script, "application/x-javascript"));
        getRequestList.add(new RawRequestProcess(this.mContext, "/favicon.ico", R.drawable.app_icon, "image/x-icon"));
    }

    private void addPostRequestProcess() {
        postRequestList.add(new InputRequestProcess(this));
    }

    @Override
    public void start(int timeout, boolean daemon) throws IOException {
        isStarted = true;
        super.start(timeout, daemon);
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_SUCCESS));
    }

    @Override
    public void stop() {
        super.stop();
        isStarted = false;
    }

    /** 仅放行回环与 RFC1918 私有网段，以及链路本地地址（部分盒子走 169.254.x.x） */
    private boolean isPrivateClient(IHTTPSession session) {
        try {
            String remote = session.getRemoteIpAddress();
            if (remote == null || remote.isEmpty()) return false;
            InetAddress addr = InetAddress.getByName(remote);
            return addr.isLoopbackAddress()
                    || addr.isSiteLocalAddress()
                    || addr.isLinkLocalAddress()
                    || addr.isAnyLocalAddress();
        } catch (Throwable th) {
            // 解析不出来就当作不可信
            return false;
        }
    }

    /**
     * 确保拼接出的路径没有逃出根目录。
     *
     * <p>zip 条目名与 URL 片段都可能含 {@code ../}，直接字符串拼接会让调用方
     * 写到应用私有目录甚至覆盖自身文件。
     */
    static File resolveWithin(File root, String relative) throws IOException {
        File target = new File(root, relative);
        String rootPath = root.getCanonicalPath();
        String targetPath = target.getCanonicalPath();
        if (!targetPath.equals(rootPath) && !targetPath.startsWith(rootPath + File.separator)) {
            throw new IOException("path escapes root: " + relative);
        }
        return target;
    }

    /** 上传/新建目录的落点：目录本身可以是根目录，但文件名不能为空，也不能把落点带出根目录。 */
    static File resolveStorageChild(File root, String dir, String name) throws IOException {
        if (name == null || name.trim().isEmpty()) {
            throw new IOException("empty name");
        }
        String dirPart = dir == null ? "" : dir.trim();
        return resolveWithin(root, dirPart + "/" + name.trim());
    }

    /** 删除/写入类操作的目标：必须落在根目录之内，并且不能就是根目录本身。 */
    static File resolveStorageTarget(File root, String relative) throws IOException {
        if (relative == null || relative.trim().isEmpty()) {
            throw new IOException("empty path");
        }
        File target = resolveWithin(root, relative.trim());
        if (target.getCanonicalPath().equals(root.getCanonicalPath())) {
            throw new IOException("path is root");
        }
        return target;
    }

    /** 推送令牌：本服务监听全部网卡，局域网内任何设备都能连上来；POST 请求必须带上它。 */
    private static final String PUSH_TOKEN_KEY = "push_token";
    private static final String TOKEN_HEADER = "x-push-token";

    static String generateToken() {
        byte[] raw = new byte[16];
        new SecureRandom().nextBytes(raw);
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** 常量时间比较，避免按字符逐位比较泄露令牌。 */
    static boolean isTokenValid(String expected, String provided) {
        if (expected == null || expected.isEmpty() || provided == null || provided.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    private String getPushToken() {
        try {
            String token = Hawk.get(PUSH_TOKEN_KEY);
            if (token == null || token.isEmpty()) {
                token = generateToken();
                Hawk.put(PUSH_TOKEN_KEY, token);
            }
            return token == null ? "" : token;
        } catch (Throwable th) {
            return "";
        }
    }

    /** 请求头或查询串里带对了令牌才放行。 */
    private boolean isAuthorized(IHTTPSession session) {
        String expected = getPushToken();
        String header = session.getHeaders().get(TOKEN_HEADER);
        if (isTokenValid(expected, header)) return true;
        return isTokenValid(expected, session.getParms().get("token"));
    }

    /** 本机（播放器自己）发起的请求，例如 127.0.0.1 的 /proxy、/dns-query、/dash。 */
    private boolean isLoopbackClient(IHTTPSession session) {
        try {
            String remote = session.getRemoteIpAddress();
            if (remote == null || remote.isEmpty()) return false;
            return InetAddress.getByName(remote).isLoopbackAddress();
        } catch (Throwable th) {
            return false;
        }
    }

    /** 推送页面自身用到的静态资源（不含任何数据），不要求令牌。 */
    static boolean isPublicPageResource(String fileName) {
        return "/".equals(fileName) || "/index.html".equals(fileName)
                || "/style.css".equals(fileName) || "/ui.css".equals(fileName)
                || "/jquery.js".equals(fileName) || "/script.js".equals(fileName)
                || "/favicon.ico".equals(fileName);
    }

    private Response getProxy(Object[] rs){
        try {
            if (rs[0] instanceof NanoHTTPD.Response) return (NanoHTTPD.Response) rs[0];
            int code = (int) rs[0];
            String mime = (String) rs[1];
            InputStream stream = rs[2] != null ? (InputStream) rs[2] : null;
            Response response = NanoHTTPD.newChunkedResponse(
                    Response.Status.lookup(code),
                    mime,
                    stream
            );
            // 添加头部信息
            if (rs.length >= 4 && rs[3] instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, String> mapHeader = (Map<String, String>) rs[3];
                if(!mapHeader.isEmpty()){
                    for (String key : mapHeader.keySet()) {
                        response.addHeader(key, mapHeader.get(key));
                    }
                }
            }
            return response;
        } catch (Throwable th) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "500");
        }
    }
    @Override
    public Response serve(IHTTPSession session) {
        // 该服务监听全部网卡且无鉴权，能读写外部存储。它的用途是局域网内的
        // 手机推送，因此不能绑回环——那会直接废掉这个功能。改为只接受来自
        // 私有网段的请求：局域网推送照常，设备拿到公网地址时不再对外可达。
        if (!isPrivateClient(session)) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.FORBIDDEN,
                    NanoHTTPD.MIME_PLAINTEXT, "forbidden");
        }
        // 同一局域网里的任意设备都能访问本服务；写文件、删文件、替换接口配置这些
        // 有破坏力的请求必须带上电视上显示的地址里的令牌，否则一律拒绝。
        if (session.getMethod() == Method.POST && !isAuthorized(session)) {
            return NanoHTTPD.newFixedLengthResponse(Response.Status.FORBIDDEN,
                    NanoHTTPD.MIME_PLAINTEXT, "forbidden: push token required");
        }
        EventBus.getDefault().post(new ServerEvent(ServerEvent.SERVER_CONNECTION));
        if (!session.getUri().isEmpty()) {
            String fileName = session.getUri().trim();
            if (fileName.indexOf('?') >= 0) {
                fileName = fileName.substring(0, fileName.indexOf('?'));
            }
            if (session.getMethod() == Method.GET) {
                // 页面静态资源本身不含数据，任意局域网设备都能打开（没令牌时页面上的提交会被 403 拒绝）；
                // 其余 GET 接口（文件浏览、代理、DoH、dash 等）只允许本机（播放器自身）或带令牌的请求访问
                if (!isPublicPageResource(fileName) && !isLoopbackClient(session) && !isAuthorized(session)) {
                    return NanoHTTPD.newFixedLengthResponse(Response.Status.FORBIDDEN,
                            NanoHTTPD.MIME_PLAINTEXT, "forbidden: push token required");
                }
                for (RequestProcess process: getRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), null);
                    }
                }
                if (fileName.equals("/media")) {
                    JSONObject jsonObject = new JSONObject();
                    try {
                        jsonObject.put("title", vodName);
                        jsonObject.put("artist", artist);
                    } catch (JSONException e) {
                        e.printStackTrace();
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, jsonObject.toString());
                }
                if (fileName.equals("/proxy")) {
                    Map < String, String > params = session.getParms();
                    params.putAll(session.getHeaders());
                    params.put("request-headers", new Gson().toJson(session.getHeaders()));
                    if (params.containsKey("do")) {
                        Object[] rs = ApiConfig.get().proxyLocal(params);
                        return getProxy(rs);
                    }
                    if (params.containsKey("go")) {
                        Object[] rs = Proxy.proxy(params);
                        return getProxy(rs);
                    }
                } else if (fileName.startsWith("/file/")) {
                    try {
                        String f = fileName.substring(6);
                        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
                        // URL 片段可能含 ../，原实现直接拼接可读取外部存储之外的文件
                        File localFile = resolveWithin(new File(root), f);
                        String file = localFile.getAbsolutePath();
                        if (localFile.exists()) {
                            if (localFile.isFile()) {
                                return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, "application/octet-stream", new FileInputStream(localFile));
                            } else {
                                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, fileList(root, f));
                            }
                        } else {
                            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "File " + file + " not found!");
                        }
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, th.getMessage());
                    }
                } else if (fileName.equals("/dns-query")) {
                    String name = session.getParms().get("name");
                    byte[] rs = null;
                    try {
                        rs = OkGoHelper.dnsOverHttps.lookupHttpsForwardSync(name);
                    } catch (Throwable th) {
                        rs = new byte[0];
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/dns-message", new ByteArrayInputStream(rs), rs.length);
                } else if (fileName.equals("/m3u8")) {
                    String token = session.getParms() == null ? null : session.getParms().get("id");
                    String body = getM3u8Content(token);
                    if (body == null) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "");
                    }
                    return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/vnd.apple.mpegurl", body);
                } else if (fileName.startsWith("/dash/")) {
                    String dashData = App.getInstance().getDashData();
                    try {
                        String data = new String(Base64.decode(dashData, Base64.DEFAULT | Base64.NO_WRAP), "UTF-8");
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "application/dash+xml", data);
                    } catch (Throwable th) {
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, dashData);
                    }
                }
            } else if (session.getMethod() == Method.POST) {
                Map < String, String > files = new HashMap < String, String > ();
                try {
                    if (session.getHeaders().containsKey("content-type")) {
                        String hd = session.getHeaders().get("content-type");
                        if (hd != null) {
                            // cuke: 修正中文乱码问题
                            if (hd.toLowerCase().contains("multipart/form-data") && !hd.toLowerCase().contains("charset=")) {
                                Matcher matcher = getPattern("[ |\t]*(boundary[ |\t]*=[ |\t]*['|\"]?[^\"^'^;^,]*['|\"]?)", Pattern.CASE_INSENSITIVE).matcher(hd);
                                String boundary = matcher.find() ? matcher.group(1) : null;
                                if (boundary != null) {
                                    session.getHeaders().put("content-type", "multipart/form-data; charset=utf-8; " + boundary);
                                }
                            }
                        }
                    }
                    // 上传体积上限：NanoHTTPD 会把请求体先落到临时目录，按 Content-Length 先拦一道
                    String contentLength = session.getHeaders().get("content-length");
                    if (contentLength != null) {
                        try {
                            if (Long.parseLong(contentLength.trim()) > MAX_POST_BYTES) {
                                return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST,
                                        NanoHTTPD.MIME_PLAINTEXT, "request too large");
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    session.parseBody(files);
                } catch (IOException IOExc) {
                    return createPlainTextResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, "SERVER INTERNAL ERROR: IOException: " + IOExc.getMessage());
                } catch (NanoHTTPD.ResponseException rex) {
                    return createPlainTextResponse(rex.getStatus(), rex.getMessage());
                }
                for (RequestProcess process: postRequestList) {
                    if (process.isRequest(session, fileName)) {
                        return process.doResponse(session, fileName, session.getParms(), files);
                    }
                }
                try {
                    Map < String, String > params = session.getParms();
                    // 以下四个接口都会写/删外部存储，落点统一经过 resolveStorage* 校验
                    String root = Environment.getExternalStorageDirectory().getAbsolutePath();
                    File rootDir = new File(root);
                    if (fileName.equals("/upload")) {
                        String path = params.get("path");
                        for (String k: files.keySet()) {
                            if (k.startsWith("files-")) {
                                String fn = params.get(k);
                                String tmpFile = files.get(k);
                                File tmp = new File(tmpFile);
                                // 文件名来自上传表单，可能带 ../；必须确认落点在外部存储之内
                                File file = resolveStorageChild(rootDir, path, fn);
                                if (file.exists()) file.delete();
                                File parent = file.getParentFile();
                                if (parent != null && !parent.exists()) parent.mkdirs();
                                if (tmp.exists()) {
                                    if (fn.toLowerCase().endsWith(".zip")) {
                                        unzip(tmp, parent == null ? root : parent.getAbsolutePath());
                                    } else {
                                        FileUtils.copyFile(tmp, file);
                                    }
                                }
                                if (tmp.exists()) tmp.delete();
                            }
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/newFolder")) {
                        String path = params.get("path");
                        String name = params.get("name");
                        File file = resolveStorageChild(rootDir, path, name);
                        if (!file.exists()) {
                            file.mkdirs();
                            File flag = new File(file, ".tvbox_folder");
                            if (!flag.exists()) flag.createNewFile();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFolder")) {
                        String path = params.get("path");
                        // 传空或 ../ 会指向整块外部存储，resolveStorageTarget 直接拒绝
                        File file = resolveStorageTarget(rootDir, path);
                        if (file.exists()) {
                            FileUtils.recursiveDelete(file);
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    } else if (fileName.equals("/delFile")) {
                        String path = params.get("path");
                        File file = resolveStorageTarget(rootDir, path);
                        if (file.exists()) {
                            file.delete();
                        }
                        return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, NanoHTTPD.MIME_PLAINTEXT, "OK");
                    }
                } catch (IOException ioExc) {
                    return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST,
                            NanoHTTPD.MIME_PLAINTEXT, "BAD REQUEST: " + ioExc.getMessage());
                } catch (Throwable th) {
                    return NanoHTTPD.newFixedLengthResponse(Response.Status.BAD_REQUEST,
                            NanoHTTPD.MIME_PLAINTEXT, "BAD REQUEST: " + th.getMessage());
                }
            }
        }
        //default page: index.html
        return getRequestList.get(0).doResponse(session, "", null, null);
    }

    public void setDataReceiver(DataReceiver receiver) {
        mDataReceiver = receiver;
    }

    public DataReceiver getDataReceiver() {
        return mDataReceiver;
    }

    public boolean isStarting() {
        return isStarted;
    }

    public String getServerAddress() {
        return getServerAddress(true);
    }

    /** {@code withToken} 为 true 时带上推送令牌，这个地址就是电视上展示给手机扫描的那个。 */
    public String getServerAddress(boolean withToken) {
        String ipAddress = getLocalIPAddress(mContext);
        String base = "http://" + ipAddress + ":" + RemoteServer.serverPort + "/";
        if (!withToken) return base;
        String token = getPushToken();
        return token.isEmpty() ? base : base + "?token=" + token;
    }

    public String getLoadAddress() {
        return "http://127.0.0.1:" + RemoteServer.serverPort + "/";
    }

    public static Response createPlainTextResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, NanoHTTPD.MIME_PLAINTEXT, text);
    }

    public static Response createJSONResponse(Response.IStatus status, String text) {
        return newFixedLengthResponse(status, "application/json", text);
    }

    /**
     * 取本机在局域网里的 IPv4 地址。
     *
     * <p>旧实现只看 WifiManager：有线电视盒子没有 WiFi 时恒为 0，回退分支又只认
     * {@code eth\d+} / {@code wlan0} 两种网卡名，取不到就返回 {@code 0.0.0.0}，
     * 二维码扫出来是个打不开的地址。现在优先问系统「当前活动网络」的链路地址，
     * 再回退遍历网卡并跳过 tun / docker 等虚拟网卡，优先私有网段。
     */
    public static String getLocalIPAddress(Context context) {
        try {
            android.net.ConnectivityManager cm =
                    (android.net.ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                android.net.Network active = cm.getActiveNetwork();
                if (active != null) {
                    android.net.LinkProperties lp = cm.getLinkProperties(active);
                    if (lp != null) {
                        for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                            InetAddress a = la.getAddress();
                            if (a instanceof Inet4Address && !a.isLoopbackAddress() && !a.isLinkLocalAddress()) {
                                return a.getHostAddress();
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            java.util.Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            String fallback = null;
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(java.util.Locale.ROOT);
                if (name.startsWith("tun") || name.startsWith("tap") || name.startsWith("docker")
                        || name.startsWith("veth") || name.startsWith("rmnet") || name.startsWith("p2p")) {
                    continue;
                }
                java.util.Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String host = a.getHostAddress();
                    if (host.startsWith("192.168.") || host.startsWith("10.")
                            || host.matches("^172\\.(1[6-9]|2\\d|3[01])\\..*")) {
                        return host;
                    }
                    if (fallback == null) fallback = host;
                }
            }
            if (fallback != null) return fallback;
        } catch (Throwable ignored) {
        }
        return "127.0.0.1";
    }

    String fileTime(long time, String fmt) {
        Calendar calendar = Calendar.getInstance();
        calendar.setTimeInMillis(time);
        Date date = calendar.getTime();
        SimpleDateFormat sdf = new SimpleDateFormat(fmt);
        return sdf.format(date);
    }

    String fileList(String root, String path) {
        File file = new File(root + "/" + path);
        File[] list = file.listFiles();
        JsonObject info = new JsonObject();
        // clan:// 地址是播放器自己拼接文件列表用的，不能带令牌
        info.addProperty("remote", getServerAddress(false).replace("http://", "clan://"));
        info.addProperty("del", 0);
        if (path.isEmpty()) {
            info.addProperty("parent", ".");
        } else {
            info.addProperty("parent", file.getParentFile().getAbsolutePath().replace(root + "/", "").replace(root, ""));
        }
        if (list == null || list.length == 0) {
            info.add("files", new JsonArray());
            return info.toString();
        }
        Arrays.sort(list, new Comparator<File>() {
            @Override
            public int compare(File o1, File o2) {
                if (o1.isDirectory() && o2.isFile()) return -1;
                return o1.isFile() && o2.isDirectory() ? 1 : o1.getName().compareTo(o2.getName());
            }
        });
        JsonArray result = new JsonArray();
        for (File f: list) {
            if (f.getName().startsWith(".")) {
                if (f.getName().equals(".tvbox_folder")) {
                    info.addProperty("del", 1);
                }
                continue;
            }
            JsonObject fileObj = new JsonObject();
            fileObj.addProperty("name", f.getName());
            fileObj.addProperty("path", f.getAbsolutePath().replace(root + "/", ""));
            fileObj.addProperty("time", fileTime(f.lastModified(), "yyyy/MM/dd aHH:mm:ss"));
            fileObj.addProperty("dir", f.isDirectory() ? 1 : 0);
            result.add(fileObj);
        }
        info.add("files", result);
        return info.toString();
    }

    void unzip(File zipFilePath, String destDirectory) throws Throwable {
        File destDir = new File(destDirectory);
        if (!destDir.exists()) {
            destDir.mkdirs();
        }
        long written = 0;
        // ZipFile 与每个条目的流用完即关，不再等 GC 回收文件描述符
        try (ZipFile zip = new ZipFile(zipFilePath)) {
            Enumeration < ZipEntry > iter = (Enumeration < ZipEntry > ) zip.entries();
            while (iter.hasMoreElements()) {
                ZipEntry entry = iter.nextElement();
                // zip 条目名可能含 ../，直接拼接会让上传方写到目标目录之外
                File target;
                try {
                    target = resolveWithin(destDir, entry.getName());
                } catch (IOException e) {
                    LOG.e("Skip zip entry escaping destination: " + entry.getName());
                    continue;
                }
                if (!entry.isDirectory()) {
                    File parent = target.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    try (InputStream is = zip.getInputStream(entry)) {
                        written += extractFile(is, target.getAbsolutePath(), MAX_UNZIP_BYTES - written);
                    }
                    if (written >= MAX_UNZIP_BYTES) {
                        throw new IOException("zip too large: over " + MAX_UNZIP_BYTES + " bytes");
                    }
                } else {
                    if (!target.exists()) target.mkdirs();
                    File flag = new File(target, ".tvbox_folder");
                    if (!flag.exists()) flag.createNewFile();
                }
            }
        }
    }

    /** 单个上传的压缩包最多解压出这么多字节，防止压缩包把电视存储写满。 */
    private static final long MAX_UNZIP_BYTES = 512L * 1024 * 1024;
    /** 单个上传请求（含 multipart 原始请求体）的上限 */
    private static final long MAX_POST_BYTES = 512L * 1024 * 1024;

    /** 把一个条目写到磁盘，返回写入字节数；超过 {@code limit} 立即中止。 */
    long extractFile(InputStream inputStream, String destFilePath, long limit) throws IOException {
        File dst = new File(destFilePath);
        if (dst.exists()) dst.delete();
        long total = 0;
        try (BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(destFilePath))) {
            byte[] bytesIn = new byte[8192];
            int len;
            while ((len = inputStream.read(bytesIn)) > 0) {
                total += len;
                if (total > limit) {
                    throw new IOException("unzip exceeds limit");
                }
                bos.write(bytesIn, 0, len);
            }
        }
        return total;
    }

}
