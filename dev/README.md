# Pantebex Dev-Netz

Lokales Netz zum Ausprobieren: Postgres, Agora, der Pantebex-Dienst, ein Velocity-Proxy und zwei Paper-Server. Nur für
die Entwicklung. Tokens, Forwarding-Secret und Offline-Modus sind öffentliche Testwerte.

| Service    | Image                                   | Zugriff                         |
|------------|-----------------------------------------|---------------------------------|
| `postgres` | `postgres:17-alpine`                    | intern                          |
| `agora`    | `ghcr.io/kalypzosolutions/agora:0.2.0`  | intern (`agora:9090`)           |
| `pantebex` | `pantebex-service:0.1.0-SNAPSHOT` (lokal, Jib) | **localhost:8080**       |
| `proxy-01` | `itzg/mc-proxy:java25`, Velocity 4.3.1  | **localhost:25565**             |
| `lobby-01` | `itzg/minecraft-server:java25`, Paper 26.3 | nur über den Proxy           |
| `lobby-02` | wie `lobby-01`                          | nur über den Proxy              |

Pantheon (Paper und Velocity) kommt als Release-Jar per `PLUGINS`, Pantebex-Paper wird aus dem Build gemountet.
`lobby-01/deliver.yml` liefert Produkt 7157412 (VIP) aus, `lobby-02/deliver.yml` Produkt 7645700 (Gems). Ein Kauf
beider Produkte zeigt also, dass ein Produkt auf den Server wartet, der es kann. Die EULA ist in `docker-compose.yml`
akzeptiert (`EULA=TRUE`).

Die `deliver.yml` wird beim Start des Containers aus `/plugins` nach `/data/plugins/Pantebex/` kopiert. Änderungen
brauchen deshalb einen Neustart des Containers (`docker compose -f dev/docker-compose.yml restart lobby-01`).

```bash
# im Repo-Root
./gradlew build :pantebex-service:jibDockerBuild --no-configuration-cache
docker compose -f dev/docker-compose.yml up -d
# Webhook als Spieler <uuid> senden (signiert mit dem Dev-Secret, braucht jq, uuidgen, openssl, curl)
dev/send-webhook.sh pantebex-service/src/test/resources/webhooks/payment-completed.json <uuid>
curl localhost:8080/health
docker compose -f dev/docker-compose.yml down -v
```

Fixtures: `payment-completed.json` (VIP), `payment-completed-gems.json` (Gems), `payment-refunded.json` u. a. unter
`pantebex-service/src/test/resources/webhooks/`. Ohne UUID bleibt die geschwärzte Test-UUID im Webhook stehen.
