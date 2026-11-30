# Como funciona

Guia de estudo: o que cada parte faz, por que foi feita assim e o que perguntariam numa entrevista sobre ela.

## O problema

Um serviço com 3 réplicas atrás de um balanceador precisa limitar "10 buscas por chave de API". Se cada réplica
contar sozinha, o cliente ganha 30. O contador tem que ficar num lugar compartilhado (Redis), e a decisão tem que
ser atômica: duas réplicas que leem "falta 1" ao mesmo tempo não podem liberar as duas.

## Peças

| Módulo | O que tem |
|---|---|
| `core` | `RedisRateLimiter`, os dois tipos de limite, os scripts Lua. Só depende do Lettuce. |
| `spring` | Propriedades `comporta.*`, o filtro HTTP, o contador do Micrometer. |
| `sample` | API de exemplo; o compose sobe duas instâncias com um Redis só. |

## Por que Lua

O Redis executa um script por vez. Ler o estado, calcular e gravar dentro do mesmo script é atômico, e custa uma
ida e volta só. A alternativa `WATCH/MULTI` funciona, mas refaz a transação quando há disputa, justamente no
momento de pico (ADR 0002).

O relógio também vem do Redis (`TIME`). Se cada réplica mandasse o próprio horário, a diferença entre os relógios
das máquinas viraria erro no limite.

## Token bucket com GCRA (`token-bucket.lua`)

Ideia do balde: cabem `C` fichas; cada pedido gasta uma; elas voltam a uma taxa fixa. O GCRA guarda o mesmo
comportamento num número só, o **TAT** (*theoretical arrival time*): o instante em que o balde estaria cheio de
novo.

- `T` = intervalo entre fichas (µs). Ex.: 10 fichas por minuto → `T` = 6 s.
- Um pedido de `n` fichas empurra o TAT para `TAT + n·T`.
- Ele é permitido se `TAT + n·T − C·T ≤ agora`, ou seja, se o balde "comporta" mais `n` fichas.

Exemplo com `C = 3`, `T = 6 s`, tudo no instante 0:

| Pedido | TAT antes | novo TAT | permitido se novo TAT − 18 s ≤ 0 | restantes |
|---|---|---|---|---|
| 1 | 0 | 6 | sim | 2 |
| 2 | 6 | 12 | sim | 1 |
| 3 | 12 | 18 | sim | 0 |
| 4 | 18 | 24 | não (24 − 18 = 6 > 0): `Retry-After` 6 s | 0 |

Detalhes que caem em entrevista:
- **Um número por cliente**, inteiro, em microssegundos. A chave expira quando o balde encheria de novo, porque
  não ter chave é igual a balde cheio.
- **Lua usa double.** Inteiro é exato até 2^53, e microssegundos desde 1970 (~1,8·10^15) cabem. O Redis 7
  converte números do `redis.call` com 17 dígitos (exato); mesmo assim o script grava com `string.format('%d', …)`
  para guardar um inteiro limpo. O `tostring` do Lua usaria 14 dígitos e daria `1.8e+15`.
- **Mudou a configuração?** Se o balde diminuiu ou a recarga ficou mais rápida, um TAT antigo pode estar mais
  longe do que a nova regra permite. O script limita o TAT a `agora + C·T` (balde vazio na regra nova) e grava
  na hora. Sem isso, relaxar um limite no meio de um incidente deixaria clientes bloqueados por horas.
- `remaining = floor((agora + C·T − TAT) / T)`.

## Janela deslizante (`sliding-window.lua`)

Um *sorted set* por cliente: cada permissão concedida é um membro com o horário como *score*.

1. `ZREMRANGEBYSCORE` remove o que saiu da janela.
2. `ZCARD` conta o que sobrou.
3. Se `contagem + n ≤ L`, grava `n` membros e libera. Se não, nega. O `Retry-After` é o horário em que sai o
   `(contagem + n − L)`-ésimo membro mais antigo, porque é quando sobra espaço para os `n`.

Cada chamada manda um UUID para compor o nome dos membros. Duas chamadas no mesmo microssegundo não se
sobrescrevem.

Por que não janela fixa (`INCR` por minuto)? O cliente gasta tudo às 12:00:59 e tudo de novo às 12:01:00: o dobro
do limite em dois segundos. A janela deslizante é exata, mas guarda uma entrada por permissão. Por isso ela serve
para limites pequenos (códigos de verificação, tentativas de login) e o token bucket serve para tráfego de API
(ADR 0001).

Pedidos negados não entram no log. Quem insiste não empurra a própria espera para frente.

## Quando o Redis cai (ADR 0003)

- **Política**: `ALLOW` (padrão, deixa passar) ou `DENY` (nega). A `Decision` volta com `degraded = true`.
- **Falhar rápido**: o Lettuce, por padrão, espera 60 s por comando e enfileira comandos enquanto reconecta. O
  starter usa `REJECT_COMMANDS` e 200 ms de timeout. Sem isso, a queda do Redis derrubaria o serviço junto.
- **Subir sem Redis**: o construtor com `RedisClient` conecta no primeiro uso. Se falhar, tenta de novo no máximo
  uma vez por segundo, e nenhuma requisição espera a tentativa de outra thread (`tryLock`).
- No HTTP, negar por falha do Redis é **503**, não 429: o cliente não passou de limite nenhum.
- Log: um aviso a cada 10 s, não um por requisição.

## O filtro HTTP (ADR 0004)

- A primeira regra que casa (path no formato `PathPattern` do Spring, mais o método) decide.
- Chave do cliente: um header configurado (ex.: `X-Api-Key`), guardado como **SHA-256**, porque chave de API em
  nome de chave do Redis é credencial vazada em `MONITOR`/backup. Sem o header, vale o IP. Cuidado: o filtro roda
  antes da autenticação, então um cliente que inventa um valor novo a cada pedido ganha orçamento novo. Use
  header só quando ele já foi validado antes (gateway); senão, limite por IP ou chame o limiter depois da
  autenticação.
- O IP é `getRemoteAddr()`. O filtro **não lê `X-Forwarded-For`**: qualquer cliente manda um valor diferente a
  cada pedido e ganha orçamento novo. Atrás de proxy, use `server.forward-headers-strategy`.
- Headers: `RateLimit-Limit`, `RateLimit-Remaining`, `RateLimit-Reset`. Na recusa, `Retry-After` e corpo
  `application/problem+json`.

## Perguntas prováveis

- *Por que não um lock distribuído?* Uma ida e volta a mais, e um lock para expirar e depurar. O script já é
  atômico.
- *E no Redis Cluster?* A chave é `prefixo:{tb|sw:limite:cliente}`, com hash tag `{}`: tudo que um script toca
  fica no mesmo slot. Isso prepara para Cluster, mas hoje o limiter só aceita `RedisClient` comum; faltaria um
  construtor com `RedisClusterClient`.
- *E se o cliente mandar 5 permissões num pedido só?* `tryAcquire(limit, key, 5)` leva as 5 ou nenhuma. Pedir mais
  que a capacidade é erro de programação (`IllegalArgumentException`), porque nunca seria atendido.
- *Como você testou a concorrência?* Quatro conexões (quatro "instâncias") com 32 threads e 200 pedidos numa
  chave de capacidade 50. Exatamente 50 passam.
