package com.onvifviewer.onvif;

/** Lỗi khi nói chuyện ONVIF. {@link Kind} giúp giao diện đưa ra thông báo phù hợp. */
public class OnvifException extends Exception {
    public enum Kind {
        /** Không kết nối được (sai IP/cổng, mất mạng, hết thời gian chờ). */
        NETWORK,
        /** Sai tài khoản/mật khẩu hoặc không đủ quyền. */
        AUTH,
        /** Thiết bị trả về SOAP Fault. */
        FAULT,
        /** Phản hồi không phải XML/ONVIF hợp lệ. */
        PARSE,
        /** Thiết bị không hỗ trợ chức năng. */
        UNSUPPORTED
    }

    public final Kind kind;

    public OnvifException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public OnvifException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }
}
