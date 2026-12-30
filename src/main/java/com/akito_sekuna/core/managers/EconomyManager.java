package com.akito_sekuna.core.managers;

import com.akito_sekuna.core.Main;
import com.akito_sekuna.core.api.IEconomyAPI;
import com.akito_sekuna.core.data.PlayerData;

import java.util.UUID;
import java.util.logging.Level;

public class EconomyManager implements IEconomyAPI {

    /** Smallest payment the economy accepts. Zero is still allowed as a free, no-op payment. */
    static final double MIN_PAYMENT = 1.0;

    private final Main plugin;

    public EconomyManager(Main plugin) {
        this.plugin = plugin;
    }

    /** True for a finite payment of at least MIN_PAYMENT, or exactly zero. */
    static boolean isValidPayment(double amount) {
        return Double.isFinite(amount) && (amount == 0 || amount >= MIN_PAYMENT);
    }

    /**
     * Balances are whole numbers, so the payment itself is rounded before it is applied.
     * Rounding only the resulting balance made the two sides of one transfer differ:
     * taking 1.5 removed 1 while giving 1.5 added 2, which created money.
     */
    static double toWholePayment(double amount) {
        return Math.round(amount);
    }

    @Override
    public double getBalance(UUID uuid) {
        PlayerData data = Main.getPlayerDataManager().get(uuid);
        if (data == null) return 0;
        return data.balance();
    }

    @Override
    public void setBalance(UUID uuid, double amount) {
        // Reject NaN/Infinity outright rather than relying on Math.round's incidental
        // NaN-to-0 behavior (see Math.round's Javadoc) or letting Infinity round to
        // Long.MAX_VALUE. A malformed amount from any caller, most likely a third-party
        // Vault-consumer plugin through AkitosVault's bridge, should be rejected and
        // logged, not silently coerced into a huge or wrong balance.
        if (!Double.isFinite(amount)) {
            plugin.getLogger().log(Level.WARNING,
                    "Rejected setBalance for {0}: amount was not finite ({1}).",
                    new Object[]{uuid, amount});
            return;
        }

        PlayerData data = Main.getPlayerDataManager().get(uuid); // now checks disk too
        if (data == null) return; // still correctly a no-op -- this player has never joined at all

        double clamped = Math.max(0, amount);
        double maxBalance = Main.getConfigManager().getMaxBalance();
        if (maxBalance >= 0 && clamped > maxBalance) {
            plugin.getLogger().log(Level.WARNING,
                    "setBalance for {0} requested {1}, clamped to configured max-balance {2}.",
                    new Object[]{uuid, clamped, maxBalance});
            clamped = maxBalance;
        }

        double whole = Math.round(clamped);
        auditLog(uuid, "setBalance", data.balance(), whole);
        Main.getPlayerDataManager().updateOffline(data.withBalance(whole));
    }

    @Override
    public void give(UUID uuid, double amount) {
        if (!isValidPayment(amount)) {
            plugin.getLogger().log(Level.WARNING,
                    "Rejected give for {0}: invalid amount ({1}), minimum is {2}.",
                    new Object[]{uuid, amount, MIN_PAYMENT});
            return;
        }
        setBalance(uuid, getBalance(uuid) + toWholePayment(amount));
    }

    @Override
    public boolean take(UUID uuid, double amount) {
        // A NaN or negative amount must never reach the balance comparison below:
        // `balance < Double.NaN` is always false in Java, so without this guard a
        // caller passing NaN (e.g. a third-party plugin parsing a malformed player
        // command through the Vault bridge) would fall through as if funds were
        // sufficient, return true, and the caller would grant whatever it was gating
        // on take() succeeding, without any balance actually being deducted (setBalance
        // would separately no-op on the resulting NaN). Rejecting here closes that path.
        if (!isValidPayment(amount)) {
            plugin.getLogger().log(Level.WARNING,
                    "Rejected take for {0}: invalid amount ({1}), minimum is {2}.",
                    new Object[]{uuid, amount, MIN_PAYMENT});
            return false;
        }

        double whole = toWholePayment(amount);
        double balance = getBalance(uuid);
        if (balance < whole) return false;
        setBalance(uuid, balance - whole);
        return true;
    }

    @Override
    public boolean has(UUID uuid, double amount) {
        return getBalance(uuid) >= toWholePayment(amount);
    }

    @Override
    public String format(double amount) {
        return String.format("%.0f %s", amount, Main.getConfigManager().getCurrencySymbol());
    }

    // Minimal audit trail for balance changes. Logged at INFO rather than a dedicated
    // file for now, no consumer plugin depends on a specific audit format or location,
    // this exists so a suspicious balance jump can be traced after the fact.
    private void auditLog(UUID uuid, String action, double oldBalance, double newBalance) {
        if (oldBalance == newBalance) return;
        plugin.getLogger().log(Level.INFO, "[economy-audit] {0} {1}: {2} -> {3}",
                new Object[]{action, uuid, oldBalance, newBalance});
    }
}

