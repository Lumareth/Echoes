package com.farlandsechoes;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Files on disk. {@code echoes.json} lists the echoes, groups, masks and settings
 * and is rewritten on every change, so it has to stay small. The frames, which are
 * nearly all of the data and never change, are written once per echo to
 * {@code recordings/<id>.json.gz} on a background thread.
 */
final class EchoStorage {
	private static final Gson GSON = new Gson();
	private static final TypeToken<List<EchoFrame>> FRAMES = new TypeToken<>() {
	};

	final Path index;
	private final Path recordings;
	private final ExecutorService writer = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Echoes recording writer");
		thread.setDaemon(true);
		return thread;
	});

	EchoStorage(Path folder) {
		this.index = folder.resolve("echoes.json");
		this.recordings = folder.resolve("recordings");
	}

	void writeIndex(Object data, Gson gson) {
		try {
			Files.createDirectories(index.getParent());
			write(index, stream -> {
				try (Writer json = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
					gson.toJson(data, json);
				}
			});
		} catch (IOException | RuntimeException exception) {
			FarlandsEchoes.LOGGER.error("Could not save echoes to {}", index, exception);
		}
	}

	/** The frames must not change afterwards. {@code onSuccess} runs on the writer thread. */
	void writeRecording(String id, List<EchoFrame> frames, Runnable onSuccess) {
		writer.execute(() -> {
			try {
				Files.createDirectories(recordings);
				write(recordingFile(id), stream -> {
					try (Writer json = new BufferedWriter(new OutputStreamWriter(
							new GZIPOutputStream(stream, 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
						GSON.toJson(frames, FRAMES.getType(), json);
					}
				});
				onSuccess.run();
			} catch (IOException | RuntimeException exception) {
				FarlandsEchoes.LOGGER.error("Could not save recording {}. It will be gone after a restart", id, exception);
			}
		});
	}

	List<EchoFrame> readRecording(String id) throws IOException {
		try (BufferedReader json = new BufferedReader(new InputStreamReader(
				new GZIPInputStream(Files.newInputStream(recordingFile(id)), 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
			return GSON.fromJson(json, FRAMES);
		} catch (JsonParseException exception) {
			throw new IOException("Damaged recording " + id, exception);
		}
	}

	void deleteRecording(String id) {
		writer.execute(() -> {
			try {
				Files.deleteIfExists(recordingFile(id));
			} catch (IOException exception) {
				FarlandsEchoes.LOGGER.warn("Could not delete recording {}", id, exception);
			}
		});
	}

	/** Copies the index aside before something is about to replace it. */
	void backUpIndex(String reason) {
		Path backup = index.resolveSibling("echoes-" + reason + "-" + System.currentTimeMillis() + ".json");
		try {
			Files.copy(index, backup, StandardCopyOption.REPLACE_EXISTING);
			FarlandsEchoes.LOGGER.warn("Kept a copy of {} as {}", index.getFileName(), backup.getFileName());
		} catch (IOException exception) {
			FarlandsEchoes.LOGGER.error("Could not back up {}", index, exception);
		}
	}

	/** Waits until everything queued has been written. */
	void close() {
		writer.shutdown();
		try {
			if (!writer.awaitTermination(60, TimeUnit.SECONDS)) {
				FarlandsEchoes.LOGGER.error("Gave up waiting for recordings to be written");
			}
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private Path recordingFile(String id) {
		return recordings.resolve(id + ".json.gz");
	}

	private interface Output {
		void writeTo(OutputStream stream) throws IOException;
	}

	/** Writes next to the target and swaps it in, so a crash cannot leave half a file. */
	private static void write(Path target, Output output) throws IOException {
		Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
		try (OutputStream stream = Files.newOutputStream(temporary)) {
			output.writeTo(stream);
		}
		try {
			Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException unsupportedAtomicMove) {
			Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
