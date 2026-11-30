package io.github.heitorschleder.comporta;

import io.lettuce.core.RedisNoScriptException;
import io.lettuce.core.ScriptOutputType;
import io.lettuce.core.api.sync.RedisCommands;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** A Lua script from the classpath, run by SHA and sent again in full when Redis no longer has it cached. */
final class LuaScript {

    private final String source;
    private final String sha;

    LuaScript(String resource, RedisCommands<String, String> commands) {
        this.source = read(resource);
        this.sha = commands.digest(source);
    }

    /** Runs the script on one key; the script must return an array of integers. */
    List<Long> run(RedisCommands<String, String> commands, String key, String... args) {
        String[] keys = {key};
        List<Long> result;
        try {
            result = commands.evalsha(sha, ScriptOutputType.MULTI, keys, args);
        } catch (RedisNoScriptException e) {
            // Redis restarted or the script cache was flushed; EVAL also caches it again.
            result = commands.eval(source, ScriptOutputType.MULTI, keys, args);
        }
        return result;
    }

    private static String read(String resource) {
        try (InputStream in = LuaScript.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Missing script " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
