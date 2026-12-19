package cn.xuexizhitu.recipes.xhs;

/**
 * 抓取桥返回的受控业务错误（HTTP 状态 + 桥错误码），由上层映射为面向客户端的 {@code BusinessException}。
 */
public class XhsBridgeException extends RuntimeException {
    private final String code;
    private final int httpStatus;

    public XhsBridgeException(String code, int httpStatus, String message) {
        super(message);
        this.code = code == null ? "INTERNAL_ERROR" : code;
        this.httpStatus = httpStatus;
    }

    public String code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
