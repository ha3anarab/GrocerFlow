package com.hassan.GrocerFlow;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTests {

    @Test
    void verifiesModularStructure() {
        ApplicationModules.of(GrocerFlowApplication.class).verify();
    }
}
