package br.pucminas.gadist.ga;

import br.pucminas.gadist.tsp.Tour;
import java.util.List;
import java.util.Random;

/** Operadores do GA: torneio, Order Crossover (OX) e mutação por inversão. */
public final class Operators {

    private Operators() {
    }

    public static int[] randomPermutation(int n, Random rnd) {
        int[] p = new int[n];
        for (int i = 0; i < n; i++) {
            p[i] = i;
        }
        for (int i = n - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int tmp = p[i];
            p[i] = p[j];
            p[j] = tmp;
        }
        return p;
    }

    public static Tour tournament(List<Tour> population, int k, Random rnd) {
        Tour best = population.get(rnd.nextInt(population.size()));
        for (int i = 1; i < k; i++) {
            Tour other = population.get(rnd.nextInt(population.size()));
            if (other.cost() < best.cost()) {
                best = other;
            }
        }
        return best;
    }

    public static int[] orderCrossover(int[] a, int[] b, Random rnd) {
        int n = a.length;
        int i = rnd.nextInt(n);
        int j = rnd.nextInt(n);
        return orderCrossover(a, b, Math.min(i, j), Math.max(i, j));
    }

    /** Copia a[from..to] e preenche o resto, a partir de to+1, na ordem em que as cidades aparecem em b. */
    static int[] orderCrossover(int[] a, int[] b, int from, int to) {
        int n = a.length;
        int[] child = new int[n];
        boolean[] used = new boolean[n];
        for (int i = from; i <= to; i++) {
            child[i] = a[i];
            used[a[i]] = true;
        }
        int write = (to + 1) % n;
        for (int k = 0; k < n; k++) {
            int city = b[(to + 1 + k) % n];
            if (!used[city]) {
                child[write] = city;
                write = (write + 1) % n;
            }
        }
        return child;
    }

    public static void invertSegment(int[] tour, Random rnd) {
        int i = rnd.nextInt(tour.length);
        int j = rnd.nextInt(tour.length);
        invert(tour, Math.min(i, j), Math.max(i, j));
    }

    static void invert(int[] tour, int from, int to) {
        while (from < to) {
            int tmp = tour[from];
            tour[from++] = tour[to];
            tour[to--] = tmp;
        }
    }
}
