package minechatlm;

import java.lang.reflect.Proxy;
import net.minecraft.SharedConstants;
import net.minecraft.WorldVersion;
import net.neoforged.neoforge.internal.versions.neoforge.NeoForgeVersion;

public final class SessionPromptTest {
    public static void main(String[] args) {
        String gameVersion = "test-minecraft-version";
        WorldVersion version = (WorldVersion) Proxy.newProxyInstance(
                WorldVersion.class.getClassLoader(), new Class<?>[] {WorldVersion.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getName")) return gameVersion;
                    throw new UnsupportedOperationException(method.getName());
                });
        SharedConstants.setVersion(version);
        String neoForgeVersion = NeoForgeVersion.class.getPackage().getImplementationVersion();
        if (neoForgeVersion == null || neoForgeVersion.isBlank()) {
            throw new AssertionError("The NeoForge jar should declare its version");
        }
        String opening = "你是伺服器內諮詢助手（Minecraft " + gameVersion
                + " / NeoForge " + neoForgeVersion + "）";
        checkOpening(opening + "。");
        AiConfig.get().packName = "範例整合包";
        checkOpening(opening + "（整合包：範例整合包）。");
        System.out.println("SessionPromptTest ok");
    }

    private static void checkOpening(String expected) {
        String prompt = SessionPrompt.systemPrompt();
        if (!prompt.startsWith(expected)) {
            throw new AssertionError("Expected opening " + expected + ", got " + prompt.lines().findFirst().orElse(""));
        }
    }
}
