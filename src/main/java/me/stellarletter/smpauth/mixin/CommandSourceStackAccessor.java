package me.stellarletter.smpauth.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * 读取命令来源栈的原始 {@link CommandSource}。
 *
 * <p>仅凭 {@code getPlayer()} 无法区分“控制台/RCON”和“命令方块/函数/execute 改了实体”：
 * 这些情况的实体都可能是 null。原始 source 才能准确判断命令是否由服务器控制台或 RCON 发出
 * （根邀请码仅允许这两者创建）。</p>
 */
@Mixin(CommandSourceStack.class)
public interface CommandSourceStackAccessor {

    @Accessor("source")
    CommandSource smpauth$getSource();
}
