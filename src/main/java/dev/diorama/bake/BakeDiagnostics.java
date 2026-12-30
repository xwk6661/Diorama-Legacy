package dev.diorama.bake;

import java.util.logging.Logger;

/** Legacy diagnostic sink with no game dependency, also usable by offline probes. */
final class BakeDiagnostics {

    private static final Logger LOG = Logger.getLogger("Diorama");

    private BakeDiagnostics() {}

    static void partial(TileKey key, int blocks, StringBuilder missing) {
        LOG.warning("Partial bake of " + key + " (" + blocks + " blocks) hit unknown chunks:" + missing);
    }
}
