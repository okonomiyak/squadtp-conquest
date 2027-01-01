package uk.iwaservice.squadtpconquest.conquest;

import com.google.gson.JsonObject;
import net.minecraft.Util;
import net.minecraftforge.fml.loading.FMLPaths;
import uk.iwaservice.squadtpconquest.SquadTpConquest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/**
 * Writes one JSON file per finished round for external tools (see https://github.com/okonomiyak/squadtp-conquest-bot).
 * {@link #FORMAT_VERSION} goes up when a field changes meaning or disappears, not when one is added.
 */
final class MatchExport {
    static final int FORMAT_VERSION = 1;
    private static final DateTimeFormatter ID_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    /** Sorts by end time; also the file name. At most 25 characters (the bot uses it as a Discord nonce). */
    static String newId(Instant endedAt) {
        return ID_TIME.format(endedAt) + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** Writes off the server thread. Readers only ever see complete {@code .json} files. */
    static void write(String id, JsonObject match) {
        String json = match.toString();
        Util.ioPool().execute(() -> {
            Path dir = FMLPaths.GAMEDIR.get().resolve(SquadTpConquest.MODID).resolve("matches");
            try {
                Files.createDirectories(dir);
                Path tmp = dir.resolve(id + ".tmp");
                Files.writeString(tmp, json);
                Files.move(tmp, dir.resolve(id + ".json"), StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                SquadTpConquest.LOGGER.error("Could not export match {} to {}", id, dir, e);
            }
        });
    }

    private MatchExport() {}
}
