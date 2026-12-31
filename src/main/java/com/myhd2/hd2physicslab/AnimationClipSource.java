package com.myhd2.hd2physicslab;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import net.neoforged.fml.ModList;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
final class AnimationClipSource {
    private AnimationClipSource() {
    }
    static Map<String, Double> lengths(String species) {
        String resource = animationResource(species);
        Map<String, Double> lengths = new HashMap<>();
        try (JsonReader reader = openReader(resource)) {
            beginAnimations(reader);
            while (reader.hasNext()) {
                String clip = reader.nextName();
                double seconds = 0.0;
                reader.beginObject();
                while (reader.hasNext()) {
                    if ("animation_length".equals(reader.nextName())) {
                        seconds = reader.nextDouble();
                    } else {
                        reader.skipValue();
                    }
                }
                reader.endObject();
                lengths.put(clip, seconds * 20.0);
            }
            return Map.copyOf(lengths);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("cannot read animation lengths from " + resource, failure);
        }
    }
    static JsonObject readClip(String species, String clip) {
        String resource = animationResource(species);
        try (JsonReader reader = openReader(resource)) {
            beginAnimations(reader);
            while (reader.hasNext()) {
                if (reader.nextName().equals(clip)) {
                    return JsonParser.parseReader(reader).getAsJsonObject();
                }
                reader.skipValue();
            }
            return null;
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("cannot read animation clip " + clip + " from " + resource, failure);
        }
    }
    private static String animationResource(String species) {
        return "/assets/hd2enemies/animations/" + species + ".animation.json";
    }
    private static JsonReader openReader(String resource) {
        return new JsonReader(new InputStreamReader(openResource(resource), StandardCharsets.UTF_8));
    }
    private static void beginAnimations(JsonReader reader) throws IOException {
        reader.beginObject();
        while (reader.hasNext()) {
            if ("animations".equals(reader.nextName())) {
                reader.beginObject();
                return;
            }
            reader.skipValue();
        }
        throw new IllegalStateException("missing animations object");
    }
    static InputStream openResource(String resource) {
        InputStream stream = AnimationClipSource.class.getResourceAsStream(resource);
        if (stream != null) {
            return stream;
        }
        try {
            var info = ModList.get().getModFileById("hd2enemies");
            if (info != null) {
                String path = resource.startsWith("/") ? resource.substring(1) : resource;
                var found = info.getFile().findResource(path);
                if (found != null && Files.isRegularFile(found)) {
                    return Files.newInputStream(found);
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("cannot open resource " + resource, failure);
        }
        throw new IllegalStateException("resource not found: " + resource);
    }
}
