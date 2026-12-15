package at.esoren.vystormworlds;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The part of a player that belongs to one world group. Items are already encoded (Base64 of Paper's item bytes),
 * so this record can be stored and tested without a server. Only the parts in {@link #parts} were captured.
 */
record PlayerState(String group, long savedAt, Set<Part> parts, String inventory, int heldSlot, String enderChest,
                   int level, float progress, int totalExperience, double health, int food, float saturation, float exhaustion,
                   List<Effect> effects, double maxHealth) {

    enum Part {
        INVENTORY, ENDER_CHEST, EXPERIENCE, HEALTH, HUNGER, EFFECTS,
        /** 1.25.0: the base value of the max-health attribute (modifiers of other plugins are left alone). */
        MAX_HEALTH;

        String id() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }

        static Part parse(String raw) {
            if (raw == null) return null;
            for (Part part : values()) if (part.id().equalsIgnoreCase(raw.strip()) || part.name().equalsIgnoreCase(raw.strip())) return part;
            return null;
        }
    }

    record Effect(String type, int duration, int amplifier, boolean ambient, boolean particles, boolean icon) {}

    PlayerState {
        parts = parts == null || parts.isEmpty() ? EnumSet.noneOf(Part.class) : EnumSet.copyOf(parts);
        inventory = inventory == null ? "" : inventory;
        enderChest = enderChest == null ? "" : enderChest;
        effects = effects == null ? List.of() : List.copyOf(effects);
        maxHealth = Double.isFinite(maxHealth) && maxHealth > 0 ? maxHealth : 0;
    }

    /** A state without a max-health base value (0 = not known: the attribute's default is used). */
    PlayerState(String group, long savedAt, Set<Part> parts, String inventory, int heldSlot, String enderChest,
                int level, float progress, int totalExperience, double health, int food, float saturation, float exhaustion, List<Effect> effects) {
        this(group, savedAt, parts, inventory, heldSlot, enderChest, level, progress, totalExperience, health, food, saturation, exhaustion, effects, 0);
    }

    /** What a player gets on the first visit to a group: nothing in the inventory, full health and food. */
    static PlayerState fresh(String group) {
        return new PlayerState(group, 0, EnumSet.allOf(Part.class), "", 0, "", 0, 0f, 0, 20.0, 20, 5f, 0f, List.of());
    }

    PlayerState retainInactive(PlayerState previous) {
        Set<Part> combined = EnumSet.noneOf(Part.class);
        combined.addAll(parts);
        combined.addAll(previous.parts);
        PlayerState inv = has(Part.INVENTORY) ? this : previous;
        PlayerState xp = has(Part.EXPERIENCE) ? this : previous;
        PlayerState hunger = has(Part.HUNGER) ? this : previous;
        return new PlayerState(group, savedAt, combined, inv.inventory, inv.heldSlot,
                has(Part.ENDER_CHEST) ? enderChest : previous.enderChest, xp.level, xp.progress, xp.totalExperience,
                has(Part.HEALTH) ? health : previous.health, hunger.food, hunger.saturation, hunger.exhaustion,
                has(Part.EFFECTS) ? effects : previous.effects, has(Part.MAX_HEALTH) ? maxHealth : previous.maxHealth);
    }

    boolean has(Part part) { return parts.contains(part); }
}
