package coconut.modules.render;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

import coconut.modules.render.AncientSpotSearch.Spot;

final class AncientSpotTracker {
    private final List<Spot> visible = new ArrayList<>();
    private final List<Spot> visibleView = Collections.unmodifiableList(visible);
    private final List<Spot> visited = new ArrayList<>();

    List<Spot> visible() {
        return visibleView;
    }

    Spot visitedAt(Predicate<Spot> inside) {
        for (Spot spot : visited) if (inside.test(spot)) return spot;
        return null;
    }

    void clear() {
        visible.clear();
        visited.clear();
    }

    void update(Predicate<Spot> inRenderRange, Predicate<Spot> playerInside) {
        var iterator = visible.iterator();
        while (iterator.hasNext()) {
            Spot spot = iterator.next();
            if (playerInside.test(spot)) {
                visited.add(spot);
                iterator.remove();
            } else if (!inRenderRange.test(spot)) {
                iterator.remove();
            }
        }
    }

    // Existing footprints are reserved before searching fresh chunk data.
    void discover(int[] columns, int width, int originX, int originZ, Predicate<Spot> playerInside) {
        for (Spot spot : visible) reserve(columns, width, originX, originZ, spot);
        for (Spot spot : visited) reserve(columns, width, originX, originZ, spot);

        for (Spot local : AncientSpotSearch.find(columns, width)) {
            Spot spot = new Spot(originX + local.x(), local.y(), originZ + local.z(),
                originX + local.maxX(), originZ + local.maxZ());
            if (playerInside.test(spot)) visited.add(spot);
            else visible.add(spot);
        }
    }

    private static void reserve(int[] columns, int width, int originX, int originZ, Spot spot) {
        int x = Math.max(0, spot.x() - originX);
        int maxX = Math.min(width, spot.maxX() - originX);
        if (x >= maxX) return;

        int z = Math.max(0, spot.z() - originZ);
        int maxZ = Math.min(width, spot.maxZ() - originZ);
        for (int row = z; row < maxZ; row++) Arrays.fill(columns, row * width + x, row * width + maxX, AncientSpotSearch.RESERVED);
    }
}
