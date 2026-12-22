package com.farlandsechoes.compat;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;
import com.mojang.brigadier.suggestion.Suggestions;

/** Command arguments and tab completion, which 26.4 rebuilt. This copy is for 26.1 to 26.3. */
public final class CommandCompat {
	private CommandCompat() {
	}

	public static ArgumentType<String> word() {
		return StringArgumentType.word();
	}

	/** A single word, or any text in quotes. */
	public static ArgumentType<String> string() {
		return StringArgumentType.string();
	}

	public static String getString(CommandContext<?> context, String name) {
		return StringArgumentType.getString(context, name);
	}

	/** Tab completion worked out on the server. */
	public static SuggestionProvider<CommandSourceStack> serverSuggestions(Suggester suggester) {
		return (context, builder) -> suggester.suggest(
				context.getSource().getServer(), context.getSource().getEntity(), context, builder);
	}

	/** Who may see and use a command. */
	public static Predicate<CommandSourceStack> requires(Predicate<CommandSourceStack> test) {
		return test;
	}

	/** Tab completion for a whole command line, as the player would get it. For tests. */
	public static CompletableFuture<Suggestions> suggestionsFor(ServerPlayer player, String command) {
		CommandDispatcher<CommandSourceStack> dispatcher = player.level().getServer().getCommands().getDispatcher();
		return dispatcher.getCompletionSuggestions(dispatcher.parse(command, player.createCommandSourceStack()));
	}
}
