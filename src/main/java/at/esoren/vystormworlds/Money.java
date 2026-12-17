package at.esoren.vystormworlds;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._integrations.vault.VaultInterface;
import org.bukkit.OfflinePlayer;

/** Entry prices through Vystorm Core's Vault bridge. Without an economy every world is free. */
final class Money {
    private final API core;

    Money(API core) { this.core = core; }

    private VaultInterface vault() {
        try {
            VaultInterface vault = core.vault();
            return vault != null && vault.isEconomyAvailable() ? vault : null;
        } catch (RuntimeException | LinkageError unavailable) { return null; }
    }

    boolean available() { return vault() != null; }

    boolean has(OfflinePlayer player, double amount) {
        VaultInterface vault = vault();
        try { return vault != null && vault.has(player, amount); } catch (RuntimeException failure) { return false; }
    }

    boolean withdraw(OfflinePlayer player, double amount) {
        VaultInterface vault = vault();
        if (vault == null) return false;
        try { return vault.withdraw(player, amount).successful(); } catch (RuntimeException failure) { return false; }
    }

    String format(double amount) {
        VaultInterface vault = vault();
        try { if (vault != null) return vault.format(amount); } catch (RuntimeException ignored) { }
        return String.format(java.util.Locale.ROOT, "%.2f", amount);
    }
}
