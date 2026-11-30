package com.argutus.companies.model;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * §71 model/seam pins (1.3.14): the HQ claim key exposure, the
 * contract gift-flag's default state, the WRITE_OFF credit kind,
 * and the reflective signatures NPCs' builder codes against.
 */
class DonationSeamsTest {

    @Test
    void hqClaimKeyExposureMirrorsHqKey() {
        Company co = new Company(UUID.randomUUID(), "Acme", UUID.randomUUID(), 0);
        assertNull(co.hqClaimKey());
        co.setHqKey("world:3:-7");
        assertEquals("world:3:-7", co.hqClaimKey());
        assertEquals(co.hqKey(), co.hqClaimKey());
    }

    @Test
    void contractGiftFlagDefaultsOffAndSets() {
        Contract ct = new Contract(UUID.randomUUID(), Contract.PosterType.FACTION, UUID.randomUUID(),
                "Argutus", "fascist", Contract.Kind.DELIVERY, "STONE", 10, "haul", 150,
                false, 0, 1000);
        assertFalse(ct.giftDeclared());
        ct.setGiftDeclared(true);
        assertTrue(ct.giftDeclared());
    }

    @Test
    void writeOffCreditKindExists() {
        assertEquals(CreditEntry.Kind.WRITE_OFF, CreditEntry.Kind.valueOf("WRITE_OFF"));
    }

    /** The signatures NPCs calls reflectively — names and types are load-bearing. */
    @Test
    void reflectiveSeamSignaturesPresent() {
        try {
            assertEquals(String.class, Class.forName("com.argutus.companies.CompanyManager")
                    .getMethod("companyHqClaimKey", UUID.class).getReturnType());
            assertEquals(boolean.class, Class.forName("com.argutus.companies.CompanyManager")
                    .getMethod("stateLevy", UUID.class, String.class, double.class).getReturnType());
            assertEquals(boolean.class, Class.forName("com.argutus.companies.CompanyManager")
                    .getMethod("bookCompanyGift", UUID.class, UUID.class, double.class, String.class).getReturnType());
            Class.forName("com.argutus.companies.CompanyManager").getMethod("acceptContract",
                    org.bukkit.entity.Player.class, Contract.class, boolean.class);
            Class.forName("com.argutus.companies.BankManager").getMethod("forgiveLoan",
                    org.bukkit.entity.Player.class, Loan.class);
            assertEquals(boolean.class, Class.forName("com.argutus.companies.hook.NpcsHook")
                    .getMethod("recordCompanyGift", UUID.class, UUID.class, double.class, String.class).getReturnType());
        } catch (ReflectiveOperationException e) {
            fail("§71 seam signature missing: " + e.getMessage());
        }
    }
}
