package lab.modelcore.pack;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lab.modelcore.composer.Json;
import static lab.modelcore.compiler.Data.*;

/** Resource layouts verified against the named Minecraft release. Only 26.3 has a shader adapter. */
public enum PackTarget {
    MC_26_4_1("26.4.1", 104, 0),
    MC_26_4("26.4", 104, 0),
    MC_26_3("26.3", 97, 1),
    MC_26_2("26.2", 88, 0),
    MC_26_1_2("26.1.2", 84, 0),
    MC_26_1_1("26.1.1", 84, 0),
    MC_26_1("26.1", 84, 0),
    MC_1_21_11("1.21.11", 75, 0),
    MC_1_21_10("1.21.10", 69, 0),
    MC_1_21_9("1.21.9", 69, 0),
    MC_1_21_8("1.21.8", 64, 0),
    MC_1_21_7("1.21.7", 64, 0),
    MC_1_21_6("1.21.6", 63, 0),
    MC_1_21_5("1.21.5", 55, 0);

    private final String client;
    private final List<Integer> format;

    PackTarget(String client, int major, int minor) {
        this.client = client;
        format = List.of(major, minor);
    }

    public String client() { return client; }
    public List<Integer> format() { return format; }
    public boolean fixed() { return format.getFirst() < 84; }
    // 1.21.11 added multi-axis element rotations and split the item atlas.
    boolean singleAxis() { return format.getFirst() < 75; }
    boolean sharedAtlas() { return format.getFirst() < 75; }
    boolean allowsAngle(double angle) {
        return Math.abs(angle)<=45 && (this!=MC_1_21_5 || angle%22.5==0);
    }
    private boolean integerFormat() { return format.getFirst() <= 64; }

    public static String releases() {
        return Arrays.stream(values()).map(PackTarget::client).collect(Collectors.joining(", "));
    }

    public static PackTarget parse(String client) {
        for (var target : values()) if (target.client.equals(client)) return target;
        throw new IllegalArgumentException("Unsupported Minecraft target " + client
            + " (Native releases: " + releases() + ")");
    }

    void checkBuild(boolean nativeOnly) {
        require(this == MC_26_3 || nativeOnly, "Minecraft " + client
            + " requires --profile native-only; Ray, Mesh and Shader Composer require 26.3");
    }

    byte[] nativeMetadata() {
        var pack = map("description", "ModelCore Native · Minecraft " + client);
        if (integerFormat()) pack.put("pack_format", format.getFirst());
        else {
            pack.put("min_format", format);
            pack.put("max_format", format);
        }
        return Json.write(map("pack", pack)).getBytes(StandardCharsets.UTF_8);
    }

    /** Validate the pack section of pack.mcmeta against a single explicit target. */
    public boolean matchesMetadata(Map<String,Object> metadata) {
        if (metadata.containsKey("supported_formats")) return false;
        if (integerFormat()) return format.getFirst().equals(metadata.get("pack_format"))
                && !metadata.containsKey("min_format") && !metadata.containsKey("max_format");
        return !metadata.containsKey("pack_format") && format.equals(metadata.get("min_format"))
                && format.equals(metadata.get("max_format"));
    }

    void validate(Map<String,Object> info, Map<String,Object> metadata) {
        boolean nativeOnly = "native-only".equals(info.get("profile"));
        checkBuild(nativeOnly);
        require(nativeOnly || !info.containsKey("profile"), "Unknown pack profile");
        require(format.equals(info.get("pack_format")) && matchesMetadata(metadata),
                "Incorrect resource format for Minecraft " + client);
        require(fixed() ? "fixed".equals(info.get("item_display")) : !info.containsKey("item_display"),
            "Incorrect item_display context for Minecraft " + client);
    }
}
