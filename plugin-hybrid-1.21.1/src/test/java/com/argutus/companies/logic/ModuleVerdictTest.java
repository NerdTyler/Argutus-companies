package com.argutus.companies.logic;

import com.argutus.companies.model.Contract;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Mmo SPEC section M6 hardening pin (1.3.16 fix wave): the predicate
 * CompanyManager.confirmContract gates on. A SERVICE contract
 * carrying the module's reserved quest prefix settles ONLY on the
 * module's verdict (the module sets COMPLETED itself); poster
 * confirmation must refuse it. Everything else keeps the ordinary
 * poster-confirm path.
 */
class ModuleVerdictTest {

    @Test
    void questPrefixedServiceContractRequiresTheModuleVerdict() {
        assertTrue(ContractMath.moduleVerdictRequired(
                Contract.Kind.SERVICE, "Quest: Clear the cellar"));
        assertTrue(ContractMath.moduleVerdictRequired(
                Contract.Kind.SERVICE, "Quest: "));
    }

    @Test
    void ordinaryServiceContractsKeepPosterConfirmation() {
        assertFalse(ContractMath.moduleVerdictRequired(
                Contract.Kind.SERVICE, "Guard the caravan to Delton"));
        assertFalse(ContractMath.moduleVerdictRequired(
                Contract.Kind.SERVICE, "A Quest: mentioned mid-text is not the prefix"));
        assertFalse(ContractMath.moduleVerdictRequired(
                Contract.Kind.SERVICE, "Quest:Missing the space is not the reserved prefix"));
        assertFalse(ContractMath.moduleVerdictRequired(Contract.Kind.SERVICE, ""));
        assertFalse(ContractMath.moduleVerdictRequired(Contract.Kind.SERVICE, null));
    }

    @Test
    void deliveryContractsAreNeverModuleVerdictGated() {
        // The confirm path is SERVICE-only; a DELIVERY contract whose
        // description happens to start with the words is completed by
        // quota, never by confirmation, and stays ungated.
        assertFalse(ContractMath.moduleVerdictRequired(
                Contract.Kind.DELIVERY, "Quest: Haul 64 stone"));
    }
}
