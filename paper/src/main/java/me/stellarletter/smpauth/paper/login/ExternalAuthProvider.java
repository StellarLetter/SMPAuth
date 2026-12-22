package me.stellarletter.smpauth.paper.login;

/** 外部登录来源。 */
public enum ExternalAuthProvider {
    MUA("MUA 联合认证"),
    MOJANG("Mojang 正版"),
    FAILED("外部认证失败");

    private final String label;

    ExternalAuthProvider(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
