package me.stellarletter.smpauth.data;

/** 认证数据操作的可预期失败；消息可以直接展示给玩家。 */
public class AuthException extends RuntimeException {
    public AuthException(String message) {
        super(message);
    }
}
