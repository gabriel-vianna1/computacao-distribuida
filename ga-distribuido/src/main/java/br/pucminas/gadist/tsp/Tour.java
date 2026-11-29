package br.pucminas.gadist.tsp;

/** Rota (permutação de cidades, base 0) com o custo já calculado. */
public record Tour(int[] order, long cost) {

    public static boolean isPermutation(int[] order, int n) {
        if (order.length != n) {
            return false;
        }
        boolean[] seen = new boolean[n];
        for (int city : order) {
            if (city < 0 || city >= n || seen[city]) {
                return false;
            }
            seen[city] = true;
        }
        return true;
    }
}
