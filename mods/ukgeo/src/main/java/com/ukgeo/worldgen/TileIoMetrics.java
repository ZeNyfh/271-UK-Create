package com.ukgeo.worldgen;

import java.util.concurrent.atomic.LongAdder;

/** Low-overhead global tile I/O and decode counters for P0/P4 observability. */
final class TileIoMetrics {
    static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("ukgeo.detailedPerfMetrics", "true"));

    private static final LongAdder PACKED_READS = new LongAdder();
    private static final LongAdder PACKED_BYTES_READ = new LongAdder();
    private static final LongAdder PACKED_READ_NANOS = new LongAdder();
    private static final LongAdder PACKED_INFLATES = new LongAdder();
    private static final LongAdder PACKED_INFLATE_NANOS = new LongAdder();
    private static final LongAdder PACKED_DEFAULT_TILES = new LongAdder();

    private static final LongAdder LOOSE_READS = new LongAdder();
    private static final LongAdder LOOSE_BYTES_READ = new LongAdder();
    private static final LongAdder LOOSE_READ_NANOS = new LongAdder();
    private static final LongAdder LOOSE_GZIP_INFLATES = new LongAdder();

    private static final LongAdder LAYER_DECODES = new LongAdder();
    private static final LongAdder LAYER_DECODE_NANOS = new LongAdder();

    private TileIoMetrics() {
    }

    static void recordPackedRead(int bytesRead, long nanos) {
        if (!ENABLED) {
            return;
        }
        PACKED_READS.increment();
        PACKED_BYTES_READ.add(bytesRead);
        PACKED_READ_NANOS.add(nanos);
    }

    static void recordPackedInflate(long nanos) {
        if (!ENABLED) {
            return;
        }
        PACKED_INFLATES.increment();
        PACKED_INFLATE_NANOS.add(nanos);
    }

    static void recordPackedDefaultTile() {
        if (!ENABLED) {
            return;
        }
        PACKED_DEFAULT_TILES.increment();
    }

    static void recordLooseRead(int bytesRead, long nanos, boolean gzip) {
        if (!ENABLED) {
            return;
        }
        LOOSE_READS.increment();
        LOOSE_BYTES_READ.add(bytesRead);
        LOOSE_READ_NANOS.add(nanos);
        if (gzip) {
            LOOSE_GZIP_INFLATES.increment();
        }
    }

    static void recordLayerDecode(long nanos) {
        if (!ENABLED) {
            return;
        }
        LAYER_DECODES.increment();
        LAYER_DECODE_NANOS.add(nanos);
    }

    static Snapshot snapshot() {
        return new Snapshot(
            PACKED_READS.sum(),
            PACKED_BYTES_READ.sum(),
            PACKED_READ_NANOS.sum(),
            PACKED_INFLATES.sum(),
            PACKED_INFLATE_NANOS.sum(),
            PACKED_DEFAULT_TILES.sum(),
            LOOSE_READS.sum(),
            LOOSE_BYTES_READ.sum(),
            LOOSE_READ_NANOS.sum(),
            LOOSE_GZIP_INFLATES.sum(),
            LAYER_DECODES.sum(),
            LAYER_DECODE_NANOS.sum()
        );
    }

    static void reset() {
        PACKED_READS.reset();
        PACKED_BYTES_READ.reset();
        PACKED_READ_NANOS.reset();
        PACKED_INFLATES.reset();
        PACKED_INFLATE_NANOS.reset();
        PACKED_DEFAULT_TILES.reset();
        LOOSE_READS.reset();
        LOOSE_BYTES_READ.reset();
        LOOSE_READ_NANOS.reset();
        LOOSE_GZIP_INFLATES.reset();
        LAYER_DECODES.reset();
        LAYER_DECODE_NANOS.reset();
    }

    record Snapshot(
        long packedReads,
        long packedBytesRead,
        long packedReadNanos,
        long packedInflates,
        long packedInflateNanos,
        long packedDefaultTiles,
        long looseReads,
        long looseBytesRead,
        long looseReadNanos,
        long looseGzipInflates,
        long layerDecodes,
        long layerDecodeNanos
    ) {
        String summary() {
            return ("packedReads=%d packedBytes=%d packedReadMs=%.3f packedInflates=%d packedInflateMs=%.3f packedDefaults=%d "
                + "looseReads=%d looseBytes=%d looseReadMs=%.3f looseGzip=%d layerDecodes=%d layerDecodeMs=%.3f"
                ).formatted(
                    packedReads,
                    packedBytesRead,
                    packedReadNanos / 1_000_000.0,
                    packedInflates,
                    packedInflateNanos / 1_000_000.0,
                    packedDefaultTiles,
                    looseReads,
                    looseBytesRead,
                    looseReadNanos / 1_000_000.0,
                    looseGzipInflates,
                    layerDecodes,
                    layerDecodeNanos / 1_000_000.0
                );
        }
    }
}
