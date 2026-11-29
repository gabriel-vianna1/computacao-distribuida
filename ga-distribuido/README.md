# Algoritmo genético distribuído (modelo de ilhas)

Trabalho prático de Computação Distribuída — PUC Minas, 2026.2. Resolve o TSP com ilhas que migram em anel.

- **Entrega 1:** gRPC, eleição Bully com época e relógios de Lamport ([`../plano-entrega1.md`](../plano-entrega1.md)).
- **Entrega 2:** tratamento de falhas, controle de réplicas (estado do coordenador replicado e checkpoint das populações) e análise de desempenho com 1, 2, 4 e 8 nós.

As decisões, os desafios e os números medidos estão em [`NOTAS-DESENVOLVIMENTO.md`](NOTAS-DESENVOLVIMENTO.md).

## Compilar e testar

É preciso ter Java 21 e Maven.

```bash
mvn clean package
```

O comando roda os testes (cerca de 1 min) e gera `target/ga-distribuido.jar`. Para gerar só o JAR, use `-DskipTests`.

## Executar

Em três terminais, dentro desta pasta:

```bash
java -jar target/ga-distribuido.jar --id=1
```

```bash
java -jar target/ga-distribuido.jar --id=2
```

```bash
java -jar target/ga-distribuido.jar --id=3
```

Inicie os três juntos: o nó 3 é eleito e, 2 s depois, começa o job. O líder imprime o resultado ao final. Sem `--exit-after-job`, os nós continuam no ar até o Ctrl+C.

Para ver a linha do tempo, gerada em `logs/timeline.txt`:

```bash
java -jar target/ga-distribuido.jar --merge-logs logs
```

Apague `logs/` e `checkpoints/` antes de cada execução nova. Os logs crescem por acréscimo, para o nó que reinicia retomar o relógio de Lamport de onde parou. Os checkpoints guardam a população de cada ilha, para ela continuar depois de uma queda.

### Opções

| Opção | Efeito |
|---|---|
| `--id=N` | ID deste nó (obrigatório) |
| `--config=ARQ` | Configuração. Padrão: `config/cluster.properties` |
| `--instances=DIR` | Pasta das instâncias. Padrão: `instances` |
| `--logs=DIR` | Pasta dos logs. Padrão: `logs` |
| `--checkpoints=DIR` | Pasta dos checkpoints das ilhas. Padrão: `checkpoints` |
| `--clock-skew-ms=N` | Desloca os timestamps de parede do log, para a demo de Lamport |
| `--exit-after-job` | Encerra o processo 3 s depois do fim do job |

### Rede local

Troque os IPs em `config/cluster.properties`, libere as portas no firewall e copie para cada máquina o JAR, `config/` e `instances/`.

## Demos prontas

Rode pelo Git Bash no Windows, ou por um shell no Linux.

```bash
bash scripts/demo-falhas.sh
```

Demonstra o tratamento de falhas: derruba o líder (o novo líder restaura o estado replicado), religa o líder, derruba uma ilha comum e a religa (ela retoma do checkpoint). No fim, confere a causalidade no log. Leva cerca de 1 min.

```bash
bash scripts/desempenho.sh kroA100 20 5
```

Executa a análise de desempenho: 1, 2, 4 e 8 nós, 20 s cada, 5 sementes (cerca de 9 min). Gera `logs/desempenho/desempenho.csv` e `desempenho.md`. Para refazer só o resumo a partir dos logs:

```bash
java -jar target/ga-distribuido.jar --perf-report logs/desempenho
```

```bash
bash scripts/comparar-ilhas.sh kroA100 15 3
```

Executa o cenário 6: 1 ilha contra 3 ilhas, com 15 s e 3 sementes.

## Ajuste de velocidade

`ga.generationDelayMs=30` em `config/cluster.properties` existe só para a demo. Sem esse freio, um job termina em poucos segundos e não dá tempo de derrubar o líder. Para medir desempenho, use `0`. Os scripts `comparar-ilhas.sh` e `desempenho.sh` já fazem isso.

`ga.checkpointInterval` (padrão 250) define a cada quantas gerações cada ilha grava a população em disco.

## Como o código está organizado

| Pacote | Conteúdo |
|---|---|
| `tsp` | Parser TSPLIB, matriz de distâncias, rota |
| `ga` | Ilha, operadores genéticos, fila de migrantes |
| `election` | Bully com época, heartbeats e timeout do líder |
| `clock` | Relógio de Lamport e log de eventos |
| `coord` | Papel de coordenador, melhor global, critérios de parada, réplica do estado (`StateReplica`) |
| `net` | Servidor gRPC, stubs, deadlines, nós suspeitos, injeção de falhas (`FaultInjection`) |
| `tools` | `LogMerger` (linha do tempo por Lamport) e `PerfReport` (análise de desempenho) |
| `Node` | Liga os papéis acima em um processo |

O checkpoint em disco fica em `ga/CheckpointStore`.

Os testes de `ClusterTest` sobem nós de verdade em localhost e reproduzem os cenários de falha: queda e volta do líder, queda e volta de uma ilha, restauração do estado replicado, retomada por checkpoint, `StopJob` perdido e partição de rede.
