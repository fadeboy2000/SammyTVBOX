package com.fongmi.android.tv.server.process;

import com.fongmi.android.tv.api.loader.BaseLoader;
import com.fongmi.android.tv.api.remote.SpiderRemote;
import com.fongmi.android.tv.server.Nano;
import com.fongmi.android.tv.server.impl.Process;

import java.util.Map;
import java.util.Objects;

import fi.iki.elonen.NanoHTTPD;
import fi.iki.elonen.NanoHTTPD.IHTTPSession;
import fi.iki.elonen.NanoHTTPD.Response;
import fi.iki.elonen.NanoHTTPD.Response.IStatus;
import fi.iki.elonen.NanoHTTPD.Response.Status;

public class Proxy implements Process {

    private static final String INVALID_RESPONSE = "Invalid proxy response";

    @Override
    public boolean isRequest(IHTTPSession session, String url) {
        return url.startsWith("/proxy");
    }

    @Override
    public Response doResponse(IHTTPSession session, String url, Map<String, String> files) {
        try {
            Map<String, String> params = session.getParms();
            params.putAll(session.getHeaders());
            params.putAll(files);
            return createResponse(BaseLoader.get().remoteProxy(params));
        } catch (Throwable e) {
            e.printStackTrace();
            return Nano.error(Objects.toString(e.getMessage(), e.toString()));
        }
    }

    private static Response createResponse(SpiderRemote.Stream rs) {
        if (rs == null) return Nano.error(INVALID_RESPONSE);
        Response response = rs.length >= 0 ? NanoHTTPD.newFixedLengthResponse(toStatus(rs.code), rs.mime, rs.body, rs.length) : NanoHTTPD.newChunkedResponse(toStatus(rs.code), rs.mime, rs.body);
        for (Map.Entry<String, String> entry : rs.headers.entrySet()) response.addHeader(entry.getKey(), entry.getValue());
        return response;
    }

    private static IStatus toStatus(int code) {
        Status status = Status.lookup(code);
        return status != null ? status : code >= 100 && code <= 599 ? new ProxyStatus(code) : Status.INTERNAL_ERROR;
    }

    private record ProxyStatus(int code) implements IStatus {

        @Override
        public String getDescription() {
            return code + " Proxy Status";
        }

        @Override
        public int getRequestStatus() {
            return code;
        }
    }
}
