package minechatlm;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.resources.IndexedAssetSource;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.VanillaPackResourcesBuilder;
import net.minecraft.server.packs.repository.PackSource;

public final class VanillaAssetsTest {
    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("kb-vanilla-assets");
        try {
            Path vanilla = temp.resolve("vanilla");
            Path english = vanilla.resolve("assets/minecraft/lang/en_us.json");
            Files.createDirectories(english.getParent());
            Files.writeString(english, """
                    {"item.minecraft.diamond":"Diamond","item.minecraft.bread":"Bread"}
                    """);

            Path assets = temp.resolve("assets");
            Files.createDirectories(assets.resolve("indexes"));
            String hash = "abcdefabcdefabcdefabcdefabcdefabcdefabcd";
            Path object = assets.resolve("objects/ab").resolve(hash);
            Files.createDirectories(object.getParent());
            Files.writeString(object, """
                    {"item.minecraft.diamond":"鑽石"}
                    """);
            Files.writeString(assets.resolve("indexes/test.json"), """
                    {"objects":{"minecraft/lang/zh_tw.json":{"hash":"%s"}}}
                    """.formatted(hash));

            Path indexedAssets = IndexedAssetSource.createIndexFs(assets, "test");
            var location = new PackLocationInfo("vanilla", Component.literal("Vanilla"), PackSource.BUILT_IN,
                    Optional.empty());
            var builder = new VanillaPackResourcesBuilder().pushAssetPath(PackType.CLIENT_RESOURCES,
                    vanilla.resolve("assets"));
            Path absent = KnowledgeBase.minecraftZhTw(builder.build(location));
            check(absent == null, "missing launcher assets leave English available");
            KnowledgeIndex fallback = KnowledgeIndex.load(null, null, List.of(vanilla), absent, null);
            check("Diamond (minecraft:diamond)".equals(fallback.displayName("minecraft:diamond")), "English fallback");

            var pack = builder.pushAssetPath(PackType.CLIENT_RESOURCES, indexedAssets).build(location);
            Path translation = KnowledgeBase.minecraftZhTw(pack);
            KnowledgeIndex localized = KnowledgeIndex.load(null, null, List.of(vanilla), translation, null);
            check("鑽石 (minecraft:diamond)".equals(localized.displayName("minecraft:diamond")), "indexed zh_tw name");
            check("Bread (minecraft:bread)".equals(localized.displayName("minecraft:bread")), "English for missing key");
            System.out.println("VanillaAssetsTest passed zh_tw and en_us fallback");
        } finally {
            VanillaKnowledgeTest.deleteTempTree(temp);
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
