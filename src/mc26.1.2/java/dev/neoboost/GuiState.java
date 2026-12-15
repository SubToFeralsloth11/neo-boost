package dev.neoboost;

import net.minecraft.client.Minecraft;

/** Version shim: where the open screen and loading overlay live differs between game versions. */
final class GuiState {
    private GuiState() {}

    static boolean screenOpen(Minecraft mc) { return mc.screen != null; }

    static boolean overlayOpen(Minecraft mc) { return mc.getOverlay() != null; }
}
