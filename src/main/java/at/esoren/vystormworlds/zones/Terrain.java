package at.esoren.vystormworlds.zones;

import java.util.EnumMap;
import java.util.Map;
import org.bukkit.Material;

/** What counts as ground. Trees, plants and other things standing on the land never do. By name, so it works without a server. */
public final class Terrain {
    private static final byte AIR = 1, WATER = 2, THING = 3, SOIL = 4, ROCK = 5;
    private static final Map<Material, Byte> KINDS = new EnumMap<>(Material.class);
    private static final String[] THINGS = {"_LEAVES", "_LOG", "_WOOD", "_STEM", "_HYPHAE", "SAPLING", "VINE", "BAMBOO", "CACTUS", "SHORT_GRASS", "TALL_GRASS", "FERN",
            "BUSH", "FLOWER", "_TULIP", "ORCHID", "ALLIUM", "BLUET", "DAISY", "LILAC", "PEONY", "ROSE", "DANDELION", "POPPY", "LILY", "_ROOTS", "CARPET", "TORCH",
            "LANTERN", "DRIPLEAF", "AZALEA", "PUMPKIN", "MELON", "BEE_NEST", "COBWEB", "SHROOMLIGHT", "PETALS", "SUGAR_CANE", "_PLANT", "SPROUTS", "FUNGUS",
            "WART", "PROPAGULE", "LITTER", "CLUSTER", "_BUD", "DRIPSTONE_SPIKE", "POINTED_DRIPSTONE", "EGG", "PICKLE", "FIRE", "LICHEN", "EYEBLOSSOM", "SPORE", "FROND"};

    static {
        for (Material material : Material.values()) {
            String name = material.name();
            if (!name.startsWith("LEGACY_")) KINDS.put(material, kind(name));
        }
    }

    private Terrain() {}

    private static byte kind(String name) {
        switch (name) {
            case "AIR", "CAVE_AIR", "VOID_AIR", "LIGHT", "STRUCTURE_VOID" -> { return AIR; }
            case "WATER", "BUBBLE_COLUMN", "KELP", "KELP_PLANT", "SEAGRASS", "TALL_SEAGRASS", "ICE" -> { return WATER; }
            case "SNOW", "LAVA", "COCOA", "BROWN_MUSHROOM", "RED_MUSHROOM", "BROWN_MUSHROOM_BLOCK", "RED_MUSHROOM_BLOCK", "MUSHROOM_STEM", "MANGROVE_ROOTS" -> { return THING; }
            case "GRASS_BLOCK", "DIRT", "COARSE_DIRT", "ROOTED_DIRT", "PODZOL", "MYCELIUM", "MUD", "MUDDY_MANGROVE_ROOTS", "SAND", "RED_SAND", "GRAVEL", "CLAY",
                    "MOSS_BLOCK", "PALE_MOSS_BLOCK", "FARMLAND", "DIRT_PATH", "SNOW_BLOCK", "POWDER_SNOW" -> { return SOIL; }
            default -> { }
        }
        if (name.contains("CORAL") && !name.endsWith("_BLOCK")) return THING;
        for (String thing : THINGS) if (name.contains(thing)) return THING;
        return ROCK;
    }

    private static byte of(Material material) {
        Byte kind = KINDS.get(material);
        return kind == null ? ROCK : kind;
    }

    public static boolean air(Material material) { return of(material) == AIR; }
    public static boolean watery(Material material) { return of(material) == WATER; }
    public static boolean fluid(Material material) { return material == Material.LAVA || of(material) == WATER; }
    public static boolean ground(Material material) { return of(material) >= SOIL; }
    public static boolean soil(Material material) { return of(material) == SOIL; }
    public static boolean rock(Material material) { return of(material) == ROCK; }
}
