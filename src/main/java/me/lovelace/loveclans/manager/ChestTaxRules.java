package me.lovelace.loveclans.manager;

/** Pure rules of the weekly chest tax. */
public final class ChestTaxRules {
    private ChestTaxRules() {
    }

    /** True once a debt ({@code unpaidSince > 0}) has been outstanding for the whole grace period. */
    public static boolean graceExpired(long unpaidSince, long now, long graceMillis) {
        return unpaidSince > 0L && now - unpaidSince >= graceMillis;
    }
}
