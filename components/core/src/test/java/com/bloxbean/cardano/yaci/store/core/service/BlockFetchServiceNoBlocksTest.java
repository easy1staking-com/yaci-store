package com.bloxbean.cardano.yaci.store.core.service;

import com.bloxbean.cardano.yaci.core.model.Era;
import com.bloxbean.cardano.yaci.core.protocol.chainsync.messages.Point;
import com.bloxbean.cardano.yaci.helper.BlockRangeSync;
import com.bloxbean.cardano.yaci.helper.BlockSync;
import com.bloxbean.cardano.yaci.store.common.config.StoreProperties;
import com.bloxbean.cardano.yaci.store.common.domain.Cursor;
import com.bloxbean.cardano.yaci.store.common.service.CursorService;
import com.bloxbean.cardano.yaci.store.core.configuration.GenesisConfig;
import com.bloxbean.cardano.yaci.store.core.metrics.MetricsService;
import com.bloxbean.cardano.yaci.store.core.service.publisher.ByronBlockEventPublisher;
import com.bloxbean.cardano.yaci.store.core.service.publisher.ShelleyBlockEventPublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * MsgNoBlocks must not stop sync silently. Amaru refuses ranges above 1000 blocks and Dingo above max(5000, 3k)
 * (bloxbean/yaci-store#1312). The service restarts chain-sync from the DB cursor instead.
 */
class BlockFetchServiceNoBlocksTest {
    private static final Point FROM = new Point(1000, "aa".repeat(32));
    private static final Point TO = new Point(900000, "bb".repeat(32));

    private BlockRangeSync blockRangeSync;
    private BlockSync blockSync;
    private CursorService cursorService;
    private StoreProperties storeProperties;
    private BlockFetchService blockFetchService;

    @BeforeEach
    void setUp() {
        blockRangeSync = mock(BlockRangeSync.class);
        blockSync = mock(BlockSync.class);
        cursorService = mock(CursorService.class);
        storeProperties = mock(StoreProperties.class);
        when(storeProperties.isPrimaryInstance()).thenReturn(true);
        // startSync() starts the keep-alive thread; with a mocked interval of 0 it would loop and fill the mocks
        when(storeProperties.getKeepAliveInterval()).thenReturn(60_000);

        blockFetchService = new BlockFetchService(
                mock(ApplicationEventPublisher.class),
                mock(MetricsService.class),
                blockRangeSync,
                blockSync,
                cursorService,
                mock(EraService.class),
                storeProperties,
                mock(GenesisConfig.class),
                mock(ShelleyBlockEventPublisher.class),
                mock(ByronBlockEventPublisher.class));
    }

    @AfterEach
    void stopKeepAlive() {
        ReflectionTestUtils.invokeMethod(blockFetchService, "stopKeepAliveThread");
    }

    @Test
    void rangeRefused_restartsChainSyncFromCursor() {
        Cursor cursor = Cursor.builder().slot(5000L).block(4000L).blockHash("cc".repeat(32)).era(Era.Conway).build();
        when(cursorService.getCursor()).thenReturn(Optional.of(cursor));

        blockFetchService.noBlockFound(FROM, TO);

        verify(blockRangeSync, timeout(2000)).stop();
        verify(blockSync, timeout(2000)).startSync(eq(new Point(5000L, "cc".repeat(32))), eq(blockFetchService));
    }

    @Test
    void rangeRefusedBeforeAnyCursor_restartsChainSyncFromRangeStart() {
        when(cursorService.getCursor()).thenReturn(Optional.empty());

        blockFetchService.noBlockFound(FROM, TO);

        verify(blockSync, timeout(2000)).startSync(eq(FROM), eq(blockFetchService));
    }

    @Test
    void blockMissingInSyncMode_restartsChainSyncAfterADelay() {
        ReflectionTestUtils.setField(blockFetchService, "syncMode", true);
        Cursor cursor = Cursor.builder().slot(5000L).block(4000L).blockHash("cc".repeat(32)).era(Era.Conway).build();
        when(cursorService.getCursor()).thenReturn(Optional.of(cursor));

        blockFetchService.noBlockFound(FROM, FROM);

        verify(blockSync, after(500).never()).startSync(any(), any());
        verify(blockSync, timeout(5000)).stop();
        verify(blockSync, timeout(5000)).startSync(eq(new Point(5000L, "cc".repeat(32))), eq(blockFetchService));
    }

    @Test
    void notPrimaryInstance_doesNothing() {
        when(storeProperties.isPrimaryInstance()).thenReturn(false);

        blockFetchService.noBlockFound(FROM, TO);

        verify(blockSync, after(500).never()).startSync(any(), any());
        verify(blockRangeSync, never()).stop();
    }
}
