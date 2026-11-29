| Nós | Execuções | Gap final médio | Desvio | Gerações/s (total) | Vazão relativa |
|---|---|---|---|---|---|
| 1 | 5 | 4.62% | 3.47 | 6628 | 1x |
| 2 | 5 | 8.46% | 3.59 | 7645 | 1.15x |
| 4 | 5 | 4.50% | 1.72 | 8456 | 1.28x |
| 8 | 5 | 4.24% | 2.77 | 7218 | 1.09x |

Tempo até o melhor global atingir cada gap alvo (média das execuções que atingiram):

| Nós | gap ≤ 10% | gap ≤ 7.5% | gap ≤ 5% |
|---|---|---|---|
| 1 | 0.2 s (5/5), speedup 1x | 0.2 s (4/5) | 0.2 s (3/5) |
| 2 | 0.3 s (3/5) | 0.3 s (2/5) | 1.2 s (1/5) |
| 4 | 0.6 s (5/5), speedup 0.33x | 0.6 s (5/5) | 0.6 s (3/5) |
| 8 | 1.1 s (5/5), speedup 0.18x | 1.3 s (4/5) | 3.4 s (3/5) |

Speedup = tempo médio com 1 nó ÷ tempo médio com N nós, só quando todas as execuções dos dois lados atingiram o alvo. "a/b" é quantas das b execuções atingiram o alvo.
