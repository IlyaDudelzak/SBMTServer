package com.skyblockm.tweaks.telemetry.sbmtserver.util;

import java.util.BitSet;

/**
 * Палитра цветов карты Minecraft (MapState.colors, 128x128 = 16384 байта).
 */
public final class MinecraftMapPalette {

    public static final int MAP_WIDTH = 128;
    public static final int MAP_HEIGHT = 128;
    public static final int MAP_BYTES = MAP_WIDTH * MAP_HEIGHT;

    private static final int[][] BASE_COLORS = {
            {0, 0, 0}, {127, 178, 56}, {247, 233, 163}, {199, 199, 199}, {255, 0, 0},
            {160, 160, 255}, {167, 167, 167}, {0, 124, 0}, {255, 255, 255}, {164, 168, 184},
            {151, 109, 77}, {112, 112, 112}, {64, 64, 255}, {143, 119, 72}, {255, 252, 245},
            {216, 127, 51}, {178, 76, 216}, {102, 153, 216}, {229, 229, 51}, {127, 204, 25},
            {242, 127, 165}, {76, 76, 76}, {153, 153, 153}, {76, 127, 153}, {127, 63, 178},
            {51, 76, 178}, {102, 76, 51}, {102, 127, 51}, {153, 51, 51}, {25, 25, 25},
            {250, 238, 77}, {92, 219, 213}, {74, 128, 255}, {0, 217, 58}, {129, 86, 49},
            {112, 2, 0}, {209, 177, 161}, {159, 82, 36}, {149, 87, 108}, {112, 108, 138},
            {186, 133, 36}, {103, 117, 53}, {160, 77, 78}, {57, 41, 35}, {135, 107, 98},
            {87, 92, 92}, {122, 73, 88}, {76, 62, 92}, {76, 50, 35}, {76, 82, 42},
            {142, 60, 46}, {37, 22, 16}, {189, 48, 49}, {148, 63, 97}, {92, 25, 29},
            {22, 126, 134}, {58, 142, 140}, {86, 44, 62}, {20, 180, 133}, {100, 100, 100},
            {216, 175, 147}, {127, 167, 150}
    };

    private static final float[] MULTIPLIERS = {0.705f, 0.862f, 1.0f, 0.529f};
    private static final int[] COLOR_PALETTE = new int[256];

    static {
        for (int i = 0; i < 256; i++) {
            int baseColorId = i >>> 2;
            int shadeId = i & 3;

            if (baseColorId < BASE_COLORS.length) {
                int[] base = BASE_COLORS[baseColorId];
                float mult = MULTIPLIERS[shadeId];
                int r = Math.clamp(Math.round(base[0] * mult), 0, 255);
                int g = Math.clamp(Math.round(base[1] * mult), 0, 255);
                int b = Math.clamp(Math.round(base[2] * mult), 0, 255);
                COLOR_PALETTE[i] = (r << 16) | (g << 8) | b;
            } else {
                COLOR_PALETTE[i] = 0;
            }
        }
    }

    private MinecraftMapPalette() {
    }

    /**
     * Преобразует байт цвета карты Minecraft в 24-битный RGB (0xRRGGBB).
     */
    public static int toRgb(byte mapColorByte) {
        return COLOR_PALETTE[mapColorByte & 0xFF];
    }

    /**
     * Подсчитывает количество уникальных отрендеренных RGB-цветов на карте.
     * Все пустые/невалидные индексы (0..3 и 248..255), дающие 0x000000, считаются одним цветом.
     */
    public static int countUniqueRgbColors(byte[] colors) {
        if (colors == null || colors.length == 0) {
            return 0;
        }
        BitSet seenIndices = new BitSet(256);
        for (byte b : colors) {
            seenIndices.set(b & 0xFF);
        }

        // Уникальные RGB среди встреченных индексов (не более 256 значений)
        int[] uniqueRgb = new int[seenIndices.cardinality()];
        int count = 0;
        for (int idx = seenIndices.nextSetBit(0); idx >= 0; idx = seenIndices.nextSetBit(idx + 1)) {
            int rgb = COLOR_PALETTE[idx];
            boolean exists = false;
            for (int j = 0; j < count; j++) {
                if (uniqueRgb[j] == rgb) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                uniqueRgb[count++] = rgb;
            }
        }
        return count;
    }

    /**
     * Находит ближайший индекс байта карты Minecraft для заданного RGB (полезно для тестов и конвертации).
     */
    public static byte nearestColorByte(int rgb) {
        int r = (rgb >>> 16) & 0xFF;
        int g = (rgb >>> 8) & 0xFF;
        int b = rgb & 0xFF;

        int bestIdx = 0;
        int bestDist = Integer.MAX_VALUE;
        for (int i = 4; i < BASE_COLORS.length * 4; i++) {
            int pRgb = COLOR_PALETTE[i];
            int dr = r - ((pRgb >>> 16) & 0xFF);
            int dg = g - ((pRgb >>> 8) & 0xFF);
            int db = b - (pRgb & 0xFF);
            int dist = dr * dr + dg * dg + db * db;
            if (dist < bestDist) {
                bestDist = dist;
                bestIdx = i;
                if (dist == 0) {
                    break;
                }
            }
        }
        return (byte) bestIdx;
    }
}
