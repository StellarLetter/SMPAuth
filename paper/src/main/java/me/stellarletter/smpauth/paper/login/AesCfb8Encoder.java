package me.stellarletter.smpauth.paper.login;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToByteEncoder;

import javax.crypto.Cipher;

/** 出站 AES/CFB8 加密（插在长度前缀处理器之前，使长度也进入加密流）。 */
final class AesCfb8Encoder extends MessageToByteEncoder<ByteBuf> {

    private final Cipher cipher;

    AesCfb8Encoder(Cipher cipher) {
        this.cipher = cipher;
    }

    @Override
    protected void encode(ChannelHandlerContext ctx, ByteBuf in, ByteBuf out) {
        byte[] input = new byte[in.readableBytes()];
        in.readBytes(input);
        out.writeBytes(cipher.update(input));
    }
}
