package br.pucminas.gadist.tsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TspInstanceTest {

    private static final Path INSTANCES = Path.of("instances");

    // Rota ótima publicada na TSPLIB (berlin52.opt.tour), numerada a partir de 1.
    private static final int[] BERLIN52_OPT = {
        1, 49, 32, 45, 19, 41, 8, 9, 10, 43, 33, 51, 11, 52, 14, 13, 47, 26, 27, 28, 12, 25, 4, 6, 15, 5, 24,
        48, 38, 37, 40, 39, 36, 35, 34, 44, 46, 16, 29, 50, 20, 23, 30, 2, 7, 42, 21, 17, 3, 18, 31, 22};

    @Test
    void parsesBerlin52() throws IOException {
        TspInstance tsp = TspInstance.load(INSTANCES, "berlin52");
        assertEquals("berlin52", tsp.name());
        assertEquals(52, tsp.size());
        assertEquals(7542L, tsp.optimum());
    }

    @Test
    void optimalTourOfBerlin52CostsExactly7542() throws IOException {
        TspInstance tsp = TspInstance.load(INSTANCES, "berlin52");
        int[] zeroBased = new int[BERLIN52_OPT.length];
        for (int i = 0; i < zeroBased.length; i++) {
            zeroBased[i] = BERLIN52_OPT[i] - 1;
        }
        assertEquals(7542L, tsp.cost(zeroBased));
    }

    @Test
    void parsesKroA100() throws IOException {
        TspInstance tsp = TspInstance.load(INSTANCES, "kroA100");
        assertEquals(100, tsp.size());
        assertEquals(21282L, tsp.optimum());
    }

    @Test
    void distanceIsRoundedToNearestInteger(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("t3.tsp"), """
                NAME: t3
                TYPE: TSP
                DIMENSION: 3
                EDGE_WEIGHT_TYPE: EUC_2D
                NODE_COORD_SECTION
                1 0 0
                2 1 1
                3 3 4
                EOF
                """);
        TspInstance tsp = TspInstance.load(dir, "t3");
        assertEquals(1, tsp.distance(0, 1)); // sqrt(2) = 1,41 -> 1
        assertEquals(5, tsp.distance(0, 2));
        assertEquals(4, tsp.distance(1, 2)); // sqrt(13) = 3,61 -> 4
        assertEquals(1 + 4 + 5, tsp.cost(new int[] {0, 1, 2}));
    }

    @Test
    void rejectsNonEuc2d(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("x.tsp"), """
                NAME: x
                DIMENSION: 2
                EDGE_WEIGHT_TYPE: GEO
                NODE_COORD_SECTION
                1 0 0
                2 1 1
                EOF
                """);
        assertThrows(IOException.class, () -> TspInstance.load(dir, "x"));
    }

    @Test
    void gapIsRelativeToOptimum() throws IOException {
        TspInstance tsp = TspInstance.load(INSTANCES, "berlin52");
        assertEquals(0.0, tsp.gap(7542), 1e-9);
        assertEquals(0.1, tsp.gap(8296), 1e-3);
    }

    @Test
    void tourValidityChecksPermutation() {
        assertTrue(Tour.isPermutation(new int[] {2, 0, 1}, 3));
        assertFalse(Tour.isPermutation(new int[] {2, 2, 1}, 3));
        assertFalse(Tour.isPermutation(new int[] {0, 1}, 3));
        assertFalse(Tour.isPermutation(new int[] {0, 1, 3}, 3));
    }
}
