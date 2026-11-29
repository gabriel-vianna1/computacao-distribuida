package br.pucminas.gadist.ga;

/**
 * Parâmetros de uma ilha. {@code generationDelayMs} não existe no plano: é só um freio para a demo,
 * porque sem ele o job pode acabar antes de dar tempo de derrubar o líder.
 */
public record GaConfig(
        int population,
        int tournamentK,
        double crossoverRate,
        double mutationRate,
        int elitism,
        int migrationInterval,
        int migrationSize,
        long seedBase,
        int generationDelayMs) {
}
