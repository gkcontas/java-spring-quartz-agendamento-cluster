# Agendamento em cluster com Quartz

Agendamento persistente com Quartz rodando em várias instâncias da mesma
aplicação, coordenadas só pelo PostgreSQL. Jobs e triggers vivem no banco, então
sobrevivem a restart e são vistos por todos os nós; quando um nó morre no meio de
uma execução, outro nó percebe e executa de novo o que pediu recuperação. Em cima
disso: misfire policies, jobs com parâmetros, reagendamento em runtime, agendamento
dentro da transação de negócio — e a comparação, nas mesmas três instâncias e no
mesmo banco, com o ShedLock usado no projeto 10.

O ponto não é "um cron que roda". É o que acontece em volta dele: quem executa o
horário que caiu enquanto o cluster estava fora, o que sobra quando o nó morre com
o job pela metade, por que a recuperação obriga o job a ser idempotente, o que um
deploy faz com um cron alterado em produção, e o que o ShedLock simplesmente não
tem como saber.

## Tecnologias

- **Java 21** e **Spring Boot 3.5** (Web, JDBC, Quartz, Validation, Actuator)
- **Quartz 2.5** com job store JDBC em cluster (`LocalDataSourceJobStore` do
  Spring, que participa das transações da aplicação)
- **ShedLock 6.6** (provider JDBC, horário do banco) para a comparação
- **PostgreSQL 16** com **Flyway** — o Flyway é dono também das tabelas `QRTZ_`
- **Lombok** nas classes de domínio
- **JUnit 5**, **AssertJ**, **Awaitility** e **Testcontainers** nos testes
- **Docker Compose** para o ambiente local

## Como rodar

```bash
docker compose up -d
./gradlew bootJar
```

Três instâncias, cada uma com um `NODE_ID` próprio — ele vira o `instanceId` do
Quartz e precisa ser único no cluster:

```bash
NODE_ID=node-a java -jar build/libs/quartz-cluster-scheduling-1.0.0.jar --server.port=8091
NODE_ID=node-b java -jar build/libs/quartz-cluster-scheduling-1.0.0.jar --server.port=8092
NODE_ID=node-c java -jar build/libs/quartz-cluster-scheduling-1.0.0.jar --server.port=8093
```

## A API

| Método | Rota | O que faz |
|---|---|---|
| `POST` | `/schedules` | Cria um job de sonda com cron, misfire policy, duração, serial ou não, recuperável ou não |
| `GET` | `/schedules`, `/schedules/{group}/{name}` | Triggers com estado, próximo disparo, policy e parâmetros |
| `PUT` | `/schedules/{group}/{name}/cron` | Troca o cron em runtime, mantendo a policy |
| `POST` | `/schedules/{group}/{name}/pause`, `/resume`, `/run` | Pausa, retoma, dispara agora |
| `DELETE` | `/schedules/{group}/{name}` | Remove job e trigger |
| `GET` | `/executions/summary?job=&periodSeconds=` | Execuções por nó, duplicadas, recuperadas, sobrepostas, ticks perdidos, atraso |
| `POST` | `/invoices`, `GET` `/invoices/{id}` | Fatura com lembrete agendado na mesma transação |
| `POST` | `/payments/seed?count=`, `GET` `/payments/summary` | Pagamentos pendentes para o job de liquidação |

```bash
# sonda a cada 5 s, 200 ms de trabalho, uma execução por vez no cluster todo
curl -s -X POST localhost:8091/schedules -H 'Content-Type: application/json' -d '{
  "name":"report","cron":"*/5 * * * * ?","misfirePolicy":"FIRE_ONCE_NOW",
  "durationMs":200,"serial":true,"recoverable":true}'

# operador muda o horário sem deploy; qualquer nó atende
curl -s -X PUT localhost:8093/schedules/probe/report/cron \
  -H 'Content-Type: application/json' -d '{"cron":"0 */1 * * * ?"}'

# o que aconteceu, contado no banco
curl -s 'localhost:8092/executions/summary?job=report&periodSeconds=60'

# fatura com lembrete; se a transação falhar, não sobra lembrete órfão
curl -s -X POST localhost:8091/invoices -H 'Content-Type: application/json' \
  -d '{"customer":"acme","amount":125.50,"remindAt":"2026-12-24T12:00:00Z"}'
```

## Como funciona

### O cluster é o banco

Não existe coordenador. Cada nó tem o mesmo `instanceName` e um `instanceId`
próprio, faz check-in em `QRTZ_SCHEDULER_STATE` a cada 5 s e disputa os triggers
vencidos nas tabelas do Quartz. Quem ganha a disputa executa; os demais nem ficam
sabendo. Dois requisitos que não aparecem em nenhum erro: relógios sincronizados
entre os nós (o horário de disparo é calculado por cada um) e `instanceId` único —
dois processos com o mesmo id se confundem um com o outro.

As tabelas `QRTZ_` vêm de uma migration Flyway (o script oficial do jar 2.5.0), e
não do `initialize-schema` do Spring Boot: com `always`, cada nó que sobe recria as
tabelas e apaga a agenda do cluster que está rodando.

### Recuperação e idempotência

Um nó que para de fazer check-in é dado como morto depois de ~`clusterCheckinInterval`
+ 7,5 s. O primeiro nó a perceber assume os registros dele em `QRTZ_FIRED_TRIGGERS`:
jobs com `requestsRecovery=true` são executados de novo, com `isRecovering()`
verdadeiro e o horário original no `JobDataMap`; os demais são só liberados.

Isso faz a entrega ser *pelo menos uma vez*, e o job precisa aguentar. A liquidação
de pagamentos trabalha em lotes de 100 com commit por lote, cada lote pegando só
linhas ainda `PENDING` com `FOR UPDATE SKIP LOCKED`. A execução recuperada não
recomeça do zero: continua exatamente de onde o nó morto parou.

### Misfire

Um disparo atrasado além do `misfireThreshold` (10 s aqui; 60 s no padrão do
Quartz) é um *misfire*, e a policy do trigger decide o que fazer:

| Policy | O que faz com os horários perdidos |
|---|---|
| `FIRE_ONCE_NOW` | uma execução agora por tudo que passou, e segue a agenda |
| `DO_NOTHING` | descarta e espera o próximo horário |
| `IGNORE_MISFIRES` | executa cada horário perdido, um atrás do outro |

A armadilha é o threshold: atraso menor que ele **não é misfire**, e os disparos
atrasados rodam todos, qualquer que seja a policy. Com o padrão de 60 s, um
`DO_NOTHING` de minuto em minuto executa mesmo assim o disparo que caiu durante um
restart de 40 s.

### Concorrência

`@DisallowConcurrentExecution` vale para o cluster todo, por `JobDetail`: enquanto
uma execução roda em qualquer nó, os triggers do job ficam `BLOCKED` no banco. Sem
a anotação, um job mais longo que o intervalo se sobrepõe a si mesmo — inclusive
em nós diferentes.

### Parâmetros

O `JobDataMap` é persistido. Com `useProperties=true` o store só aceita `String`;
sem isso, qualquer objeto vai serializado em Java para uma coluna `BYTEA`, e o
deploy que muda aquela classe não consegue mais ler a própria agenda. O lembrete de
fatura guarda só o id, como texto.

### Jobs declarados no código x mudanças em runtime

A liquidação é declarada no código; o horário dela pode ser trocado pela API. Os
dois caminhos brigam no deploy:

| Modo | Operador mudou o cron pela API | Código mudou o cron |
|---|---|---|
| sobrescrever sempre (`overwrite-existing-jobs: true`) | **deploy desfaz** | aplicado |
| nunca sobrescrever (`false`) | mantido | **nunca chega ao banco** |
| versionado (o usado) | mantido | aplicado quando `definition-version` sobe |

O reconciliador guarda a versão da definição no `JobDataMap` do job. Um nó da
versão anterior subindo no meio de um rolling deploy vê uma versão maior no banco e
não mexe em nada.

### Agendar dentro da transação

Com o job store do Spring, `scheduler.scheduleJob` usa a conexão da transação em
andamento: a fatura e o lembrete são gravados juntos, e um rollback desfaz os dois.
Dois efeitos colaterais, ambos cobertos por teste:

- **lock do cluster até o commit.** Gravar um job pega o lock `TRIGGER_ACCESS` em
  `QRTZ_LOCKS` (`lockOnInsert`), e dentro da transação de negócio ele só é solto
  no commit. Todo nó precisa do mesmo lock para disparar qualquer coisa: uma
  transação lenta que agenda um job atrasa o cluster inteiro.
- **o aviso chega antes do commit.** O Quartz acorda a thread do scheduler quando
  o trigger é gravado. Se ela consulta antes do commit, não vê nada e volta a
  dormir por até 30 s (`idleWaitTime`). O serviço acorda o scheduler de novo num
  `afterCommit`, em transação própria. O teste agenda dentro de uma transação que
  demora 500 ms para commitar e exige o lembrete no horário; sem o aviso, ele só
  sai no próximo poll.

### Quartz x ShedLock

O ShedLock (projeto 10) é um lock com prazo em volta de um `@Scheduled`: cada nó
tem o próprio timer, e o lock só decide quem executa aquele tick. Não existe
agenda em lugar nenhum, então não há quem lembre de um tick que ninguém executou.

## Testes

20 testes de integração, com PostgreSQL real via Testcontainers num container
singleton. O scheduler fica em standby no perfil de teste; cada teste que precisa
dele o inicia e usa nomes de job próprios.

- **misfire**: trigger com início no passado deve os disparos desde então, como um
  cluster que esteve fora — horário de hora em hora, cinco horas atrás:
  `IGNORE_MISFIRES` executa 5, `FIRE_ONCE_NOW` 1, `DO_NOTHING` 0; e o mesmo
  `DO_NOTHING` 6 s atrás (abaixo do threshold) executa os disparos atrasados;
- **recuperação**: o banco recebe exatamente o que um nó morto deixa (check-in
  parado, `QRTZ_FIRED_TRIGGERS` em `EXECUTING`); o nó vivo reexecuta só o job
  recuperável, com o horário original, e a liquidação termina os 700 pagamentos
  restantes sem liquidar nenhum duas vezes;
- **concorrência**: job de 2,5 s a cada segundo se sobrepõe; o serial não;
- **reconciliador**: o mesmo histórico de deploys contra os três modos;
- **job data**: objeto que não é `String` recusado antes de chegar ao banco;
- **transação**: rollback leva o lembrete junto, lembrete dispara no horário
  mesmo com commit lento, transação lenta segura o lock do cluster;
- **ShedLock**: `lockAtMostFor` menor que o job deixa a segunda execução começar
  em cima da primeira;
- **API**: criação, reagendamento mantendo a policy, pausa, disparo manual, `404`,
  `409` e mensagens de validação.

```bash
./gradlew clean build
```

## Resultados

**Setup:** uma única sessão; jar empacotado em JDK 21 (Corretto 21.0.5), heap
padrão, daemon do Gradle parado; PostgreSQL 16 no Docker na mesma máquina
(i7-8700, 12 CPUs), recriado no início; três instâncias (`node-a`, `node-b`,
`node-c`, portas 8091–8093) reiniciadas entre os experimentos; contagens feitas
na tabela `job_execution`, onde cada execução grava início e fim em autocommit.
Tudo reproduzível com `bench/run.sh`; a saída bruta está em `bench/results.txt`.

### Nó morto no meio da execução (`kill -9`)

Job de 15 s a cada 30 s; o nó que executava foi morto 3 s depois do início.

| | Quartz, `requestsRecovery=true` | Quartz, sem recuperação | ShedLock (`lockAtMostFor` 60 s, tick de 20 s) |
|---|---|---|---|
| execução interrompida | **reexecutada por outro nó 13,8 s depois** | perdida | perdida |
| ticks seguintes | normais | normais | **3 pulados** (lock preso até expirar) |
| próxima execução após o kill | 13,8 s | próximo horário | **76,6 s** |

Os 13,8 s são o check-in de 5 s mais a tolerância de 7,5 s do Quartz. O ShedLock
não tem como saber que o dono do lock morreu: espera o `lockAtMostFor`, que por sua
vez precisa ser maior que o job mais longo.

Liquidação de 30 000 pagamentos em lotes de 100, nó morto 4 s depois do início:

| | |
|---|---|
| liquidados pelo nó morto antes do kill | 11 000 |
| recuperação começou | 10,2 s depois do kill, em outro nó |
| liquidados pela execução recuperada | 19 000, em 6,7 s |
| pendentes no fim / liquidados duas vezes | **0 / 0** |

### Cluster inteiro fora

Três sondas a cada 5 s, uma por policy, e a sonda do ShedLock no mesmo cron. Os
três nós parados juntos e religados.

| Fora por | `IGNORE_MISFIRES` | `FIRE_ONCE_NOW` | `DO_NOTHING` | ShedLock |
|---|---|---|---|---|
| 68 s (além do threshold) | **0 perdidos**, o mais atrasado rodou 65 s depois | 13 perdidos, 1 execução no lugar | 13 perdidos | 13 perdidos, em silêncio |
| 9 s (abaixo do threshold de 10 s) | executou o atrasado | executou o atrasado | **executou o atrasado** | perdido |

No segundo caso o `DO_NOTHING` executou o horário que caiu durante a parada: para o
Quartz aquilo não foi misfire, só atraso. O ShedLock, que não guarda agenda, não
recupera nada em nenhum dos dois casos.

### Restart do cluster com triggers vencidos

Dez sondas a cada 5 s, cinco ciclos de parar e religar os três nós:

| `acquireTriggersWithinLock` | Execuções | Mesmo horário executado duas vezes |
|---|---|---|
| `false` (padrão do Quartz) | 243 | **3** |
| `true` (o usado) | 248 | **0** |

Em operação normal não houve duplicata (seção seguinte); elas aparecem na rajada
de disparos atrasados de quando o cluster volta.

### `instanceId` duplicado

Com um job serial e recuperável rodando no `node-a`, um quarto processo subiu com
`NODE_ID=node-a`. No startup ele "recuperou" a si mesmo: encontrou em
`QRTZ_FIRED_TRIGGERS` uma execução em nome de `node-a` e a executou de novo **3,3 s
depois, com a original ainda rodando** — duas execuções simultâneas de um job
`@DisallowConcurrentExecution`.

### Job mais longo que o intervalo

Job de 15 s com cron de 10 s, 90 s de observação:

| | Execuções | Sobreposições | Máximo simultâneo | Atraso máximo |
|---|---|---|---|---|
| Quartz, concorrente | 9 | 8 | 2 | 20 ms |
| Quartz, `@DisallowConcurrentExecution` | 5 | **0** | 1 | 9,8 s (3 horários absorvidos) |
| ShedLock, `lockAtMostFor` 5 s | 9 | **8** | 2 | 31 ms |

O ShedLock com `lockAtMostFor` menor que o job se comporta igual a um job sem lock
nenhum: o lock expira, o tick seguinte de outro nó adquire e roda em cima.

### Operação normal e custo

Sonda de 200 ms a cada 5 s por dois minutos, nas duas ferramentas ao mesmo tempo:

| | Execuções | Duplicadas | Por nó | Atraso p50 / p99 |
|---|---|---|---|---|
| Quartz | 24 | 0 | **node-a 24** | 10 / 20 ms |
| ShedLock | 38 | 0 | a 20, b 7, c 11 | 6 / 55 ms |

O Quartz não distribui: o nó que criou o trigger e já sabe o próximo horário ganha
a disputa toda vez.

Transações no PostgreSQL por minuto (descontada a base de 15/min sem nenhum nó):

| | Transações/min |
|---|---|
| 3 nós com Quartz, nenhum trigger vencendo | **124** (check-in e polling) |
| + ShedLock a cada 5 s | +107 |
| + sonda Quartz a cada 5 s | +71 |

Por disparo o custo é parecido; a diferença é que o Quartz cobra o seu mesmo
parado. 20 lembretes de fatura criados pela API dispararam com atraso p50 de 15 ms
e máximo de 17 ms.

## Decisões e limites

- **`acquireTriggersWithinLock: true`**. O padrão do Quartz adquire triggers só com
  um update otimista de estado. Na rajada de um restart do cluster, com vários
  triggers vencidos, isso deixou dois nós dispararem o mesmo horário (tabela
  acima). O lock serializa a aquisição entre os nós — o mesmo lock que já é usado
  em cada disparo.
- **`lockOnInsert` no padrão.** Desligar tira o lock do caminho de quem agenda, mas
  depende das constraints do banco para não corromper o estado sob concorrência.
  A regra adotada é a outra: transação que agenda job é curta.
- **Quartz não balanceia carga.** O nó que já sabe o próximo horário costuma
  disputá-lo primeiro; numa agenda leve, um nó executa quase tudo. Quem precisa
  dividir trabalho usa o job para enfileirar, não para processar.
- **ShedLock continua sendo a escolha certa** para "não rodar duas vezes a
  limpeza de madrugada": zero tabela de agenda, zero custo ocioso, um
  `@Scheduled` que todo mundo entende. Quartz se paga quando o horário perdido
  importa, quando o job precisa ser retomado, ou quando a agenda muda em runtime.
- **Um job por fatura** é o modelo do Quartz para lembretes pontuais e funciona
  bem em milhares; em milhões, uma tabela própria varrida por um job periódico é
  mais barata que um trigger por linha.
- O fuso das expressões cron é declarado (`America/Sao_Paulo`), e não herdado do
  host em que cada nó sobe.
