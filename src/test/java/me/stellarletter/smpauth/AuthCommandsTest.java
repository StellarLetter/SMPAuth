package me.stellarletter.smpauth;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AuthCommandsTest {

    @BeforeAll
    static void bootstrapRegistries() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void inviteAsIsRegisteredWithSerializableArguments() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        assertDoesNotThrow(() -> AuthCommands.register(dispatcher));

        CommandNode<CommandSourceStack> inviteAs = dispatcher.getRoot().getChild("invite-as");
        assertNotNull(inviteAs);
        // requires 不能是裸 lambda（Fabric 26.4 启动期会拒绝），沿用 /auth 的 PermissionProviderCheck
        assertTrue(inviteAs.getRequirement().getClass().getSimpleName().endsWith("PermissionProviderCheck"),
                inviteAs.getRequirement().getClass().getName());

        CommandNode<CommandSourceStack> player = inviteAs.getChild("player");
        assertNotNull(player);
        assertNotNull(player.getCommand(), "不带深度/数量时应按 0 0 执行");
        assertSerializableArgument(player);

        CommandNode<CommandSourceStack> depth = player.getChild("maxDepth");
        assertNotNull(depth);
        assertSerializableArgument(depth);

        CommandNode<CommandSourceStack> count = depth.getChild("maxCount");
        assertNotNull(count);
        assertNotNull(count.getCommand());
        assertSerializableArgument(count);
    }

    @Test
    void reusableAndGroupCommandsAreRegisteredWithSerializableArguments() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        assertDoesNotThrow(() -> AuthCommands.register(dispatcher));

        CommandNode<CommandSourceStack> invite = dispatcher.getRoot().getChild("invite");
        assertNotNull(invite.getChild("multiple").getCommand(), "/invite multiple 不带参数应按 0 0 0 执行");
        CommandNode<CommandSourceStack> multiUses = invite.getChild("multiple")
                .getChild("maxDepth").getChild("maxCount").getChild("maxUses");
        assertNotNull(multiUses.getChild("groups"));
        assertSerializableArgument(multiUses.getChild("groups"));
        // 建码可选世界组
        CommandNode<CommandSourceStack> createGroups = invite.getChild("create")
                .getChild("maxDepth").getChild("maxCount").getChild("groups");
        assertNotNull(createGroups);
        assertSerializableArgument(createGroups);

        CommandNode<CommandSourceStack> multipleAs = dispatcher.getRoot().getChild("invite-multiple-as");
        assertNotNull(multipleAs);
        assertTrue(multipleAs.getRequirement().getClass().getSimpleName().endsWith("PermissionProviderCheck"));
        assertSerializableArgument(multipleAs.getChild("player").getChild("maxDepth")
                .getChild("maxCount").getChild("maxUses").getChild("groups"));

        CommandNode<CommandSourceStack> auth = dispatcher.getRoot().getChild("auth");
        assertNotNull(auth.getChild("multiple"));
        assertNotNull(auth.getChild("holdup").getChild("code").getChild("groups"));
        assertNotNull(auth.getChild("area").getChild("target").getChild("groups"));
        assertSerializableArgument(auth.getChild("holdup").getChild("code").getChild("groups"));
    }

    @Test
    void hubIsRegisteredWithoutPermissionRequirement() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        AuthCommands.register(dispatcher);
        CommandNode<CommandSourceStack> hub = dispatcher.getRoot().getChild("hub");
        assertNotNull(hub);
        assertNotNull(hub.getCommand());
        // 无权限要求：任何来源（包括普通玩家）默认都满足
        assertTrue(hub.getRequirement().test(null));
    }

    @Test
    void inviteCreateTreeStillAcceptsNoArguments() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        AuthCommands.register(dispatcher);
        CommandNode<CommandSourceStack> create = dispatcher.getRoot().getChild("invite").getChild("create");
        assertNotNull(create.getCommand());
    }

    private static void assertSerializableArgument(CommandNode<CommandSourceStack> node) {
        if (!(node instanceof ArgumentCommandNode<?, ?> argumentNode)) {
            throw new AssertionError("expected an argument node: " + node.getName());
        }
        ArgumentType<?> type = argumentNode.getType();
        assertDoesNotThrow(() -> SerializableArgument.castOrThrow(type));
    }
}
