# Pantebex

Pantebex liefert Tebex-Bestellungen ohne das Tebex-Plugin aus. Ein kleiner Dienst nimmt die
[Webhooks](https://docs.tebex.io/developers/webhooks/overview) von Tebex an, legt jede Bestellung in einem Store ab und
schreibt sie in die Spielerdaten des Empfängers. [Agora](https://github.com/KalypzoSolutions/agora) schickt diese
Änderung sofort an den Server, auf dem der Spieler gerade ist, und das Paper-Plugin liefert dort aus. Es gibt kein
Polling und keine Tebex-API-Aufrufe vom Server aus. Pantebex baut auf [Pantheon](https://github.com/KalypzoSolutions/pantheon)
auf. Die vollständige Spezifikation steht in
[`pantebex.md`](https://github.com/KalypzoSolutions/pantheon/blob/main/docs/pantebex.md).

```
Tebex ──webhook──▶ pantebex-service ──gRPC (agora-client)──▶ Agora ──DocChanged──▶ Paper: pantebex-paper
                     │ Create pantebex:orders/<tbx-…>                                 │ onChange(PENDING_ORDERS)
                     └ Apply  add pending_orders += tbx-…                             │ oder PlayerJoinEvent
                                                                                       ├ PantebexOrderEvent (async)
                                                                                       ├ default-actions
                                                                                       └ product actions
```

| Modul              | Inhalt                                                       |
|--------------------|--------------------------------------------------------------|
| `pantebex-service` | Webhook-Empfänger, Docker-Image `ghcr.io/kalypzosolutions/pantebex-service` |
| `pantebex-paper`   | Paper-Plugin (`pantebex-paper-<version>.jar` an den GitHub-Releases) |

## Unterstützte Webhooks

| Typ                                                                 | Was der Worker tut                                                                 |
|---------------------------------------------------------------------|------------------------------------------------------------------------------------|
| `validation.webhook`                                                | Antwortet mit `{"id": "<id>"}`. Tebex schickt ihn beim Anlegen und Validieren des Endpoints |
| `payment.completed`                                                 | Bestellung anlegen und bei allen Empfängern in `pending_orders` eintragen          |
| `payment.refunded`                                                  | `status` setzen, Bestellung bei allen Empfängern aus `pending_orders` entfernen    |
| `payment.dispute.opened`, `payment.dispute.lost`                    | `status` = `3` (Chargeback), Bestellung aus `pending_orders` entfernen             |
| `payment.dispute.won`                                               | `status` = `1`, Bestellung wieder eintragen                                        |
| `recurring-payment.ended`                                           | Bestellung der letzten Zahlung aus `pending_orders` entfernen, `status` bleibt     |
| alle anderen (`payment.declined`, `basket.*`, `recurring-payment.started` …) | Mit `200` quittiert und verworfen                                    |

Zurückgenommen wird in v1 nichts: Refunds, Disputes und Abo-Ende entfernen nur noch nicht Ausgeliefertes.

## Endpoint bei Tebex anlegen

1. Tebex > Developers > Webhooks > Endpoints: URL `https://<deine-domain>/tebex/webhook` eintragen.
2. Das Secret der Endpoint-Seite als `TEBEX_WEBHOOK_SECRET` setzen.
3. Tebex schickt einen `validation.webhook`. Der Dienst prüft die Signatur und antwortet mit der `id`, dann gilt der
   Endpoint als validiert.

Jeder Webhook wird geprüft (IP, Signatur `X-Signature`, JSON, Typ), in einer lokalen SQLite-Inbox gespeichert und erst
dann mit `200` beantwortet. Ein Worker überträgt die Inbox nach Agora, Agora muss dafür nicht erreichbar sein.

## Konfiguration

| Variable                 | Bedeutung                                                                  |
|--------------------------|----------------------------------------------------------------------------|
| `PANTHEON_AGORA_ADDRESS` | Adresse von Agora, wie auf den Nodes (`agora:9090`)                        |
| `PANTHEON_NODE_ID`       | `pantebex`                                                                 |
| `PANTHEON_AGORA_TOKEN`   | Token aus `AGORA_TOKENS_FILE` (Zeile `pantebex=<token>`)                   |
| `TEBEX_WEBHOOK_SECRET`   | Secret aus Tebex > Developers > Webhooks > Endpoints                       |
| `PANTEBEX_PORT`          | Default `8080`                                                             |
| `PANTEBEX_IP_ALLOWLIST`  | Default die beiden Tebex-IPs `18.209.80.3,54.87.231.232`, leer = keine IP-Prüfung |
| `PANTEBEX_IP_HEADER`     | Header mit der Client-IP, Default `CF-Connecting-IP`, leer = Adresse der Verbindung |
| `PANTEBEX_DATA_DIR`      | Verzeichnis der Inbox, Default `/data`, muss persistent sein               |
| `PANTEBEX_LOG_LEVEL`     | Log-Stufe von `de.kalypzo.pantebex`, Default `INFO`                        |

Fehlt `TEBEX_WEBHOOK_SECRET` oder eine Agora-Variable, oder ist das Datenverzeichnis nicht schreibbar, startet der Dienst
nicht. Secrets und Token stehen nie im Log.

**IP-Header:** `PANTEBEX_IP_HEADER` ist nur vertrauenswürdig, wenn der Dienst ausschließlich über Cloudflare erreichbar
ist, sonst setzt ihn jeder Client selbst. Bei Headern im Stil von `X-Forwarded-For` zählt der erste Eintrag, und den
kann ein Client fälschen. Der eigentliche Schutz ist die Signatur.

## Betrieb

- **Ein Container, eine Instanz**, wie Agora. Das Volume `/data` muss persistent sein und gesichert werden: Dort liegt
  `inbox.db`, und offene Webhooks, auf die schon `200` kam, kommen nicht wieder, wenn es verloren geht.
- `docker run -p 8080:8080 -v pantebex-data:/data -e … ghcr.io/kalypzosolutions/pantebex-service:<version>`
- **GHCR-Paket:** Der erste Push nach GHCR legt das Paket privat an. Einmalig in den GitHub-Paket-Einstellungen auf
  öffentlich stellen, sonst schlägt `docker pull ghcr.io/kalypzosolutions/pantebex-service` ohne Login fehl.
- **`GET /health`** liefert `{pending, oldestPendingSeconds, dead}`. Status `200`, solange die Inbox schreibbar ist und
  der Worker-Thread läuft, sonst `503`. Der HTTP-Server verwirft Requests, die länger als 30 s stocken.
- **`dead`-Einträge** (Agora lehnt dauerhaft ab, Body nicht lesbar) bleiben liegen. Nach einer Korrektur setzt man sie
  von Hand zurück:

  ```bash
  sqlite3 /data/inbox.db "UPDATE inbox SET state='pending', attempts=0, next_try_at=0 WHERE state='dead';"
  ```
- **Hängender Claim:** Stürzt ein Server mitten in der Auslieferung ab, bleibt der Spieler in `claimed` des
  Order-Dokuments, und die Bestellung wird nicht mehr automatisch versucht. Ein Admin entscheidet anhand der
  `FULFILMENT`-Versuche, ob er den Claim entfernt (nochmal ausliefern) oder die Produkte in `delivered` einträgt
  (Spec §7, Garantie).
- Agora braucht die Zeile `pantebex=<token>` in `AGORA_TOKENS_FILE`.

### Fehlerfälle

| Fall                              | Verhalten                                                              |
|-----------------------------------|------------------------------------------------------------------------|
| Agora nicht erreichbar            | Tebex bekommt `200`, der Worker holt den Webhook später nach           |
| Dienst nicht erreichbar           | Tebex stellt später erneut zu                                          |
| Inbox nicht schreibbar            | `503` an Tebex, Fehler-Log, `/health` meldet `503`                     |
| Spieler offline                   | Bestellung wartet in `pending_orders`, Check beim nächsten Join        |
| Produkt hier nicht auslieferbar   | Bleibt offen für einen Server, der es kann (deliver.yml-Eintrag oder Plugin) |
| Doppelter Webhook                 | Kein doppeltes Ausliefern, `claimed` und `delivered` fangen es ab       |

## deliver.yml

`plugins/Pantebex/deliver.yml` auf dem Paper-Server. Die Datei darf sich zwischen Servern unterscheiden. Ein Produkt
ohne Eintrag, das auch kein Plugin ausliefert, wartet auf einen Server, der es kann. `default-actions` sollten überall
gleich sein.

```yaml
default-actions:              # für jedes Produkt, vor dessen eigenen actions
  - {type: chat, message: "<success>Danke für deinen Kauf von <highlight>{product_name}</highlight>!"}

products:
  - product_id: 6012345
    skip-default-action: false
    actions:
      - {type: title, title: "<h1>VIP", subtitle: "<p>gilt ab sofort", in: 10, stay: 60, out: 10}   # Ticks
      - {type: delay, duration: 40}                                                              # Ticks
      - {type: command, command: "lp user {uuid} parent add vip", executor: console}
      - {type: command, command: "spawn", executor: self}
```

| Action    | Felder                                   | Verhalten                                          |
|-----------|------------------------------------------|----------------------------------------------------|
| `chat`    | `message`                                | MiniMessage mit den Theme-Tags des Nodes           |
| `title`   | `title`, `subtitle`, `in`, `stay`, `out` | Zeiten in Ticks                                    |
| `delay`   | `duration`                               | Ticks, die restlichen Actions laufen danach        |
| `command` | `command`, `executor: self \| console`   | `self` als Spieler, `console` als Konsole          |

**Platzhalter:** `{player}`, `{uuid}`, `{product_id}`, `{product_name}`, `{quantity}`, `{transaction_id}`. `{player}`
und `{uuid}` kommen vom Spieler auf diesem Server. Ist der Spieler offline, ist `{player}` der zuletzt bekannte Name,
sonst die UUID. Commands sollten deshalb `{uuid}` nehmen, wo der Ziel-Befehl es akzeptiert. Tebex-`variables` und
`custom` füllt der Käufer aus, deshalb landen sie nicht in Commands.

**Menge:** Zeilen desselben Produkts werden zu einem Produkt mit summierter Menge zusammengefasst, die Actions laufen
einmal pro Produkt. Die Datei wird beim Start geprüft: Unbekannte `type`s, fehlende Felder und doppelte `product_id`s
sind ein Fehler mit Zeilenangabe, und das Plugin startet nicht.

## Event-API

```java
public final class PantebexOrderEvent extends Event implements Cancellable {
    public LocalPanPlayer player();
    public String transactionId();
    public List<OrderProduct> products();      // nur die noch offenen Produkte dieses Empfängers
    public JsonObject raw();                    // der gekürzte Webhook

    public void fulfilment(Plugin plugin, long productId, Map<String, String> ctx);
    public void fulfilment(Plugin plugin, long productId, String comment);

    public void setSkipConfiguredCommonActions(boolean skip);   // default-actions überspringen
    public void setSkipConfiguredProductActions(boolean skip);  // actions der Produkte überspringen
    public void setCancelled(boolean cancel);                   // Bestellung bleibt in pending_orders
}
public record OrderProduct(long id, String name, int quantity, Map<String, String> variables) {}
```

**Vertrag:** Wer im Event etwas ausliefert, **muss** `fulfilment(...)` für jedes ausgelieferte Produkt aufrufen. Nur
daran erkennt Pantebex, dass das Produkt erledigt ist. Ohne den Aufruf und ohne deliver.yml-Eintrag wird das Produkt bei
jedem Join erneut angeboten, und das Plugin liefert jedes Mal aus. Bietet ein Server dasselbe Produkt zum dritten Mal
ohne `fulfilment` an, loggt er eine Warnung mit allen Listenern.

- Das Event feuert einmal pro Bestellung und Empfänger, asynchron.
- Hat irgendein Listener `fulfilment(...)` gerufen, gilt das Event als nicht abgebrochen. Ein ignorierter Cancel wird
  geloggt.
- `pending_orders` und `pantebex:orders` sind intern, kein Plugin reagiert selbst darauf.

## Für Plugin-Entwickler

Das Plugin-Jar hängt an jedem [GitHub-Release](https://github.com/KalypzoSolutions/pantheon-tebex/releases). Das Plugin deklariert
`api-version: "26.3"`. Der Wert steht so im Build, weil der eldoria-plugin-yml-Generator alles unter 1.19 ablehnt
("Invalid api version: should be at least 1.19").

- **Paper-Plugins** (`paper-plugin.yml`) brauchen `serverDependencies` auf `Pantebex` mit `joinClasspath: true`, sonst
  sehen sie `PantebexOrderEvent` nicht:

  ```yaml
  dependencies:
    server:
      Pantebex: {load: BEFORE, required: true, join-classpath: true}
  ```
- **Bukkit-Plugins** (`plugin.yml`): `depend: [Pantebex]`.

## Logging und Datenschutz

Der Dienst loggt nur auf stdout (Logback, Muster `<ISO-Zeit> <STUFE> [thread] logger - msg`). Das Plugin nutzt den Logger
von Paper. Die Stufe des Dienstes steuert `PANTEBEX_LOG_LEVEL`.

| Stufe   | Inhalt                                                                                              |
|---------|-----------------------------------------------------------------------------------------------------|
| `ERROR` | Ein Mensch muss handeln: Eintrag `dead`, Inbox nicht schreibbar, `UNAUTHENTICATED`, Start abgebrochen, ungültige deliver.yml |
| `WARN`  | Auffällig, läuft weiter: erster transienter Fehler, ältester Eintrag > 5 min, falsche Signatur (`403`), Bestellung ohne Empfänger |
| `INFO`  | Eine Zeile pro Ereignis: Start/Stopp, Webhook angenommen, Eintrag erledigt, Auslieferung erledigt   |
| `DEBUG` | Fehlersuche: abgelehnte Requests, verworfene Typen und Duplikate, geplante Retries                  |
| `TRACE` | Einzelschritte, jeder gRPC-Aufruf (ohne Werte), jede Action                                         |

**Geloggt wird:** Webhook-`id`, Typ, `transaction_id`, Produkt-Id, Inbox-`seq`, Zähler, Statuscodes, Node-Id. Der Dienst
loggt keine Spieler-UUIDs, nur die Anzahl der Empfänger. Das Plugin loggt die UUID dort, wo eine Zeile sonst nicht zu
einer Beschwerde („Kauf nicht angekommen“) passt (berechtigtes Interesse, Art. 6 Abs. 1 lit. f DSGVO), aber nie den Namen.

**Nie geloggt wird:** E-Mail, IP-Adressen (auch nicht von abgelehnten Requests), Vor- und Nachname, Postleitzahl, Land,
Minecraft-Name aus dem Webhook, Preise, der Webhook-Body oder Teile davon, Header (`X-Signature`, `CF-Connecting-IP`,
`Authorization`), `TEBEX_WEBHOOK_SECRET`, `PANTHEON_AGORA_TOKEN`.

**Aufbewahrung:** Die Frist legt der Betreiber im Log-Treiber fest. Empfohlen sind 14 Tage, zum Beispiel Docker
`json-file` mit `max-size`/`max-file` oder die Retention des Log-Systems.

**Gespeicherte Daten:** Der Dienst kürzt den geprüften Body, bevor er in die Inbox und nach Agora geht. Es gibt keine
E-Mail, keine IP, keine Namen, keine Adresse und keine Preise. Behalten werden nur:

```
id, type, date
subject.transaction_id
subject.status.id
subject.customer.username.id               (Minecraft-UUID)
subject.products[].id, .name, .quantity, .username.id, .variables
subject.last_payment.transaction_id        (nur recurring-payment.*)
```

Die `variables` kopiert der Dienst unverändert in `raw`. Der Käufer gibt sie selbst ein, sie werden aber in v1 nicht in
Commands verwendet.

## Entwicklung

`./gradlew build` baut und testet beide Module (Java 25). Die Integrationstests brauchen Agora 0.2.0 in mavenLocal, in
der CI übernimmt das die Action `agora-local`. Ein lokales Netz mit Agora, Dienst, Velocity und zwei Paper-Servern
steht in [`dev/`](dev/README.md). Image: `./gradlew :pantebex-service:jibDockerBuild --no-configuration-cache`.
