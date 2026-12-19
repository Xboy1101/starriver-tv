package com.github.tvbox.osc.server;

import java.util.Map;

import fi.iki.elonen.NanoHTTPD;

/**
 * @author pj567
 * @date :2021/1/5
 * @description: 响应按键和输入
 */

public class InputRequestProcess implements RequestProcess {
    private RemoteServer remoteServer;

    public InputRequestProcess(RemoteServer remoteServer) {
        this.remoteServer = remoteServer;
    }

    @Override
    public boolean isRequest(NanoHTTPD.IHTTPSession session, String fileName) {
        if (session.getMethod() == NanoHTTPD.Method.POST) {
            switch (fileName) {
                case "/action":
                    return true;
            }
        }
        return false;
    }

    /** 缺参数时返回空串：旧写法直接 .trim()，缺参数会 NPE（被外层兜成 400 BAD REQUEST: null）。 */
    private static String param(Map<String, String> params, String key) {
        String v = params == null ? null : params.get(key);
        return v == null ? "" : v.trim();
    }

    @Override
    public NanoHTTPD.Response doResponse(NanoHTTPD.IHTTPSession session, String fileName, Map<String, String> params, Map<String, String> files) {
        DataReceiver mDataReceiver = remoteServer.getDataReceiver();
        switch (fileName) {
            case "/action":
                if (params.get("do") != null && mDataReceiver != null) {
                    String action = params.get("do");

                    switch (action) {
                        case "search": {
                            mDataReceiver.onTextReceived(param(params, "word"));
                            break;
                        }
                        case "api": {
                            mDataReceiver.onApiReceived(param(params, "url"));
                            break;
                        }
                        case "live": {
                            mDataReceiver.onLiveReceived(param(params, "url"));
                            break;
                        }
                        case "epg": {
                            mDataReceiver.onEpgReceived(param(params, "url"));
                            break;
                        }
                        case "proxys": {
                            mDataReceiver.onProxysReceived(param(params, "url"));
                            break;
                        }
                        case "push": {
                            // 暂未实现
                            mDataReceiver.onPushReceived(param(params, "url"));
                            break;
                        }
                        case "mirror": {
                            //推送当前电影、电视剧……
                            mDataReceiver.onMirrorReceived(param(params, "id"), param(params, "sourceKey"));
                            return RemoteServer.createPlainTextResponse(NanoHTTPD.Response.Status.OK, "mirrored");
                        }
                    }
                }
                return RemoteServer.createPlainTextResponse(NanoHTTPD.Response.Status.OK, "ok");
            default:
                return RemoteServer.createPlainTextResponse(NanoHTTPD.Response.Status.NOT_FOUND, "Error 404, file not found.");
        }
    }
}
