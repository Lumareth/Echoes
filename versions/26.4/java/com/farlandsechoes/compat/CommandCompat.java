package com.farlandsechoes.compat;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.commands.ServerPlayerSuggestionContext;
import com.mojang.brigadier.suggestion.Suggestions;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;

/** Command arguments and tab completion, which 26.4 rebuilt. This copy is for 26.4 and later. */
public final class CommandCompat {
	private CommandCompat() {
	}

	public static ArgumentType<String> word() {
		return StringArgument.word();
	}

	/** A single word, or any text in quotes. */
	public static ArgumentType<String> string() {
		return StringArgument.string();
	}

	public static String getString(CommandContext<?> context, String name) {
		return StringArgument.getString(context, name);
	}

	/** Tab completion worked out on the server. */
	public static SuggestionProvider<CommandSourceStack> serverSuggestions(Suggester suggester) {
		return SuggestionProviders.serverOnly((server, context, builder) -> suggester.suggest(
				server, context.getSource().entity(), context, builder));
	}

	/** Who may see and use a command. 26.4 only accepts checks it knows, so the test is wrapped in Fabric's. */
	public static Predicate<CommandSourceStack> requires(Predicate<CommandSourceStack> test) {
		return PermissionPredicates.custom(context -> {
			CommandSourceStack source = context.get(PermissionContext.COMMAND_SOURCE_STACK);
			return source != null && test.test(source);
		}, false);
	}

	/** Tab completion for a whole command line, as the player would get it. For tests. */
	public static CompletableFuture<Suggestions> suggestionsFor(ServerPlayer player, String command) {
		return player.level().getServer().getCommands().suggestionBox()
				.parse(command, new ServerPlayerSuggestionContext(player)).computeSuggestions();
	}
}
