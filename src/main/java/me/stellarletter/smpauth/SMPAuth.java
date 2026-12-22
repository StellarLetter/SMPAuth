package me.stellarletter.smpauth;

import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * SMPAuth 客户端模组（仅客户端逻辑）。
 *
 * <p>Paper 服务端负责全部认证判定；本模组只缓存客户端密钥并在进服后应答
 * {@code smpauth:login_challenge}、接收 {@code smpauth:key}。未安装本模组的玩家由服务端
 * 通过原版对话框提供密码认证。</p>
 */
public final class SMPAuth {

    public static final String MOD_ID = "smpauth";
    public static final Logger LOGGER = LoggerFactory.getLogger("SMPAuth");

    private SMPAuth() {
    }

    public static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(MOD_ID, path);
    }
}
