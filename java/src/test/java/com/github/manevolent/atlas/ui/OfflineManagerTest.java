package com.github.manevolent.atlas.ui;

import com.github.manevolent.atlas.connection.*;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.*;

class OfflineManagerTest {
    @Test
    void projectSessionsHaveNoHardwareOrFallback() {
        var manager = new Editor.OfflineConnectionManager();
        assertFalse(manager.isConnected());
        for (ConnectionFeature feature : ConnectionFeature.values()) {
            assertTrue(manager.requireConnection(feature).isEmpty());
        }
        for (SessionType session : SessionType.values()) {
            assertThrows(IOException.class, () -> manager.tryConnection(session));
            assertTrue(manager.requireConnection(session).isEmpty());
            for (ConnectionMode mode : ConnectionMode.values()) {
                assertTrue(manager.requireConnection(mode).isEmpty());
                assertTrue(manager.requireConnection(session, mode).isEmpty());
            }
        }
        assertTrue(manager.getConnection().isEmpty());
    }
}
