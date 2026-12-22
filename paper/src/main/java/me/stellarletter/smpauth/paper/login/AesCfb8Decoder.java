package me.stellarletter.smpauth.paper.login;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.MessageToMessageDecoder;

import javax.crypto.Cipher;
import java.util.List;

/** 入站 AES/CFB8 解密（插在帧分割器之前）。 */
final class AesCfb8Decoder extends MessageToMessageDecoder<ByteBuf> {

    private final Cipher cipher;

    AesCfb8Decoder(Cipher cipher) {
        this.cipher = cipher;
    }

    @Override
    protected void decode(ChannelHandlerContext ctx, ByteBuf msg, List<Object> out) {
        byte[] input = new byte[msg.readableBytes()];
        msg.readBytes(input);
        out.add(Unpooled.wrappedBuffer(cipher.update(input)));
    }
}
