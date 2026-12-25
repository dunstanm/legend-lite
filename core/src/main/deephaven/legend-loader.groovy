// =====================================================================================================================
// WARNING -- DEEPHAVEN IS NOT APACHE 2.0. The Deephaven server this loader runs on is under the Deephaven Community
// License. As lite reads its section 4, a firm may run the server for its own use, but may not let a third party define
// the schemas of the server's input tables, which the licence says include source tables. Every table this loader makes
// is one: a source table, filled from a topic or a delivered file, its schema as your deployment's model defines it.
// Deploy only models your own firm defines, or get a commercial licence from Deephaven first. Lite checks none of this.
// Read the licence itself, which comes with the server: this is lite's reading of it, not legal advice. More in
// docs/USING_DEEPHAVEN.md. (Phase 4's design, its question 1: the user, 2026-12-19.)
// =====================================================================================================================
//
// THE LEGEND LOADER, version 2 (docs/DEPLOYMENT_DESIGN_2026_11_14.md §9): fixed and versioned, kept in legend-lite's
// source and copied beside a deployment's plan by the install (datacube/demo/deephaven/install.ts), never generated. A
// Deephaven server runs it at start; it reads one deployment's plan -- data the planner rendered
// (com.legend.sql.dialect.DeephavenLoad), named by the environment's LEGEND_DEEPHAVEN_PLAN -- and makes each table the
// plan lists: read from its topic's beginning by Deephaven's own reader (KafkaTools.consumeToTable), its records' JSON
// by the table's columns, or from its delivered file, read whole (CsvTools, each column parsed as the type it is held
// as) (a day read as its text and made a LocalDate here: 42.7's JSON reader takes none, measured 2026-10-30), then kept
// as the plan says -- an appended table its latest n rows (a ring) or all of them; a milestoned table each key's latest
// record (a blink table, lastBy its key), the delete indicator's keys dropped, its milestoning columns filled: the
// record's partition-prefixed offset its batch, the open batch id, a hash of its own columns -- and published under its
// name, its declared columns alone, in order, the milestoning columns after, each checked against the plan before it is
// published (a table not as declared fails the install, naming it). The planner checked every name and value this reads
// (the dialect's part), so the loader checks only that the plan is one.
//
// Then the plan's materialized views (docs/designs/2026-12-24-materialized-views-and-availability.md), each the
// request the planner wrote for the view's function: the loader sends it to its own server, as any session would, and
// publishes the table it answers under the view's name, where the server keeps it ticking. The server listens only
// once this script has ended, so a thread does it; a view that fails is said in the log and passed by, with each view
// that reads it, and never stops the server.
import groovy.json.JsonSlurper
import io.deephaven.configuration.Configuration
import io.deephaven.csv.CsvTools
import io.deephaven.csv.parsers.Parsers
import io.deephaven.engine.context.ExecutionContext
import io.deephaven.engine.table.ColumnDefinition
import io.deephaven.kafka.KafkaTools
import io.deephaven.proto.backplane.grpc.BatchTableRequest
import io.deephaven.proto.backplane.grpc.ConfigServiceGrpc
import io.deephaven.proto.backplane.grpc.ConfigurationConstantsRequest
import io.deephaven.proto.backplane.grpc.HandshakeRequest
import io.deephaven.proto.backplane.grpc.SessionServiceGrpc
import io.deephaven.proto.backplane.grpc.TableServiceGrpc
import io.deephaven.proto.backplane.grpc.Ticket
import io.deephaven.proto.backplane.script.grpc.BindTableToVariableRequest
import io.deephaven.proto.backplane.script.grpc.ConsoleServiceGrpc
import io.deephaven.proto.backplane.script.grpc.StartConsoleRequest
import io.grpc.ClientInterceptors
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusRuntimeException
import io.grpc.netty.GrpcSslContexts
import io.grpc.netty.NettyChannelBuilder
import io.grpc.stub.MetadataUtils

def LOADER_VERSION = 2
def path = System.getenv('LEGEND_DEEPHAVEN_PLAN')
if (path == null || path.isEmpty()) {
    throw new IllegalStateException('the Legend loader: LEGEND_DEEPHAVEN_PLAN names no plan')
}
def plan = new JsonSlurper().parse(new File(path))
if (plan.kind != 'legend.deephaven.load' || plan.version != LOADER_VERSION) {
    throw new IllegalStateException('the Legend loader reads version ' + LOADER_VERSION + ' plans: ' + path + ' is '
            + plan.kind + ' version ' + plan.version)
}
def read = [
    'java.lang.String': { String n -> ColumnDefinition.ofString(n) },
    'java.time.LocalDate': { String n -> ColumnDefinition.ofString(n) },
    'double': { String n -> ColumnDefinition.ofDouble(n) },
    'long': { String n -> ColumnDefinition.ofLong(n) },
    'java.lang.Boolean': { String n -> ColumnDefinition.ofBoolean(n) },
    'java.time.Instant': { String n -> ColumnDefinition.ofTime(n) },
]
// a delivered CSV file's columns, by the Java type each is held as (a day read as text, made a date below)
def csv = [
    'java.lang.String': Parsers.STRING, 'java.time.LocalDate': Parsers.STRING, 'double': Parsers.DOUBLE,
    'long': Parsers.LONG,
    'java.lang.Boolean': Parsers.BOOLEAN, 'java.time.Instant': Parsers.DATETIME,
]
// the licence's warning (this file's top), in the server's log each time the loader makes tables
println('WARNING (legend-lite): Deephaven is under the Deephaven Community License, not Apache 2.0. As lite '
        + "reads its section 4, a third party may not define the schemas of this server's input tables, source "
        + 'tables included. The Legend loader is making the tables of deployment ' + plan.deployment + ', source '
        + 'tables whose schemas its model defines: deploy only models your own firm defines, or get a commercial '
        + 'licence from Deephaven first. Lite checks none of this (docs/USING_DEEPHAVEN.md).')
// a milestoned table's three columns, after its own: a record's batch its partition-prefixed offset; a delivered
// file's and a view's, the first
def milestoned = { table, m, List<String> own ->
    table.update(
            m.partitionPrefix != null ? m.batchIn + ' = KafkaPartition * ' + m.partitionPrefix + 'L + KafkaOffset'
                    : m.batchIn + ' = ' + m.delivery + 'L',
            m.batchOut + ' = ' + m.openBatch + 'L',
            m.digest + ' = Integer.toHexString(java.util.Objects.hash(' + own.join(', ') + '))')
            .view((own + [m.digest as String, m.batchIn as String, m.batchOut as String]) as String[])
}
// what a table is checked against: its declared columns, in order, each of the type the plan names, a milestoned
// table's three after them
def declared = { List columns, m ->
    def expected = columns.collect { [it.name as String, it.type as String] }
    if (m != null) {
        expected += [[m.digest as String, 'java.lang.String'], [m.batchIn as String, 'long'],
                [m.batchOut as String, 'long']]
    }
    expected
}
def columnsOf = { table -> table.getDefinition().getColumns().collect { [it.getName(), it.getDataType().getName()] } }
plan.tables.each { t ->
    def keep = t.keep
    def table
    if (t.source.kind == 'topic') {
        def kafka = new Properties()
        kafka.put('bootstrap.servers', t.source.brokers)
        def columns = t.columns.collect { c ->
            def of = read[c.type]
            if (of == null) throw new IllegalStateException('the Legend loader: ' + t.name + '.' + c.name + ' is held as ' + c.type)
            of(c.name as String)
        } as ColumnDefinition[]
        def type = keep.kind == 'rows' ? KafkaTools.TableType.ring(keep.rows as int)
                : keep.kind == 'all' ? KafkaTools.TableType.append()
                : keep.kind == 'current' ? KafkaTools.TableType.blink()
                : null
        if (type == null) throw new IllegalStateException('the Legend loader: ' + t.name + ' keeps ' + keep.kind)
        table = KafkaTools.consumeToTable(kafka, t.source.topic as String, KafkaTools.ALL_PARTITIONS,
                KafkaTools.ALL_PARTITIONS_SEEK_TO_BEGINNING, KafkaTools.Consume.IGNORE,
                KafkaTools.Consume.jsonSpec(columns), type)
    } else if (t.source.kind == 'file') {
        // a delivered file, read whole: its header the declared columns, each parsed as the type it is held as
        def specs = CsvTools.builder()
        t.columns.each { c ->
            def parser = csv[c.type]
            if (parser == null) throw new IllegalStateException('the Legend loader: ' + t.name + '.' + c.name + ' is held as ' + c.type)
            specs.putParserForName(c.name as String, parser)
        }
        table = CsvTools.readCsv(new File(new URI(t.source.url as String)).toPath(), specs.build())
        if (keep.kind == 'rows') table = table.tail(keep.rows as long)
    } else {
        throw new IllegalStateException('the Legend loader: ' + t.name + ' comes from a ' + t.source.kind)
    }
    def days = t.columns.findAll { it.type == 'java.time.LocalDate' }.collect { c ->
        c.name + ' = isNull(' + c.name + ') ? (java.time.LocalDate) null : java.time.LocalDate.parse(' + c.name + ')'
    }
    if (!days.isEmpty()) table = table.update(days as String[])
    def own = t.columns.collect { it.name as String }
    if (keep.kind == 'current') {
        table = table.lastBy(keep.key as String[])
        if (keep.delete != null) {
            def marked = keep.delete.values.collect { v -> 'String.valueOf(' + keep.delete.field + ').equals(`' + v + '`)' }
            table = table.where('!(' + marked.join(' || ') + ')')
        }
        table = milestoned(table, keep.milestones, own)
    } else {
        table = table.view(own as String[])
    }
    // THE CHECK AFTER INSTALLING (docs/DEPLOYMENT_DESIGN_2026_11_14.md §9): the table made is as its plan declares it,
    // or the install fails naming it
    def expected = declared(t.columns, keep.kind == 'current' ? keep.milestones : null)
    def made = columnsOf(table)
    if (made != expected) {
        throw new IllegalStateException('the Legend loader made ' + t.name + ' as ' + made + ', not as its plan declares it: '
                + expected)
    }
    binding.setVariable(t.name as String, table)
}

// THE VIEWS, each after the views it reads (the plan's order)
if (!plan.views.isEmpty()) {
    def scope = binding
    // a table operation off this script's thread needs this script's context
    def context = ExecutionContext.getContext()
    def say = { String what -> println('the Legend loader: ' + what) }
    def AUTHORIZATION = Metadata.Key.of('authorization', Metadata.ASCII_STRING_MARSHALLER)
    def PSK_HANDLER = 'io.deephaven.authentication.psk.PskAuthenticationHandler'
    // an exported table's ticket: 'e', then its id's four bytes, low byte first
    def ticket = { int id ->
        Ticket.newBuilder().setTicket(com.google.protobuf.ByteString.copyFrom([(byte) 'e', (byte) (id & 0xff),
                (byte) ((id >>> 8) & 0xff), (byte) ((id >>> 16) & 0xff), (byte) ((id >>> 24) & 0xff)] as byte[]))
                .build()
    }
    def stage = {
        // the loader signs in to its own server as a session does: by the server's pre-shared key, over its own
        // certificate where it serves one; each read where the server itself reads its settings
        def settings = Configuration.getInstance()
        def setting = { String name -> settings.hasProperty(name) ? settings.getProperty(name) : null }
        def psk = setting('authentication.psk')
        def handlers = setting('AuthHandlers')
        if (handlers == null || !handlers.contains(PSK_HANDLER) || psk == null || psk.isEmpty()) {
            say('no view of deployment ' + plan.deployment + ' is made: the loader signs in to its own server with the '
                    + "server's pre-shared key, and this server is signed in to otherwise, or names no key "
                    + '(AuthHandlers=' + handlers + ', authentication.psk '
                    + (psk == null || psk.isEmpty() ? 'not set' : 'set') + ')')
            return
        }
        def chain = setting('ssl.identity.certChainPath')
        if (chain == null && setting('ssl.identity.type') != null) {
            say('no view of deployment ' + plan.deployment + ' is made: this server serves a certificate the loader '
                    + 'does not read (ssl.identity.type=' + setting('ssl.identity.type') + ': a chain file, '
                    + 'ssl.identity.certChainPath, is read)')
            return
        }
        def host = setting('http.host')
        def port = setting('http.port')
        def builder = NettyChannelBuilder.forAddress(host == null || host == '0.0.0.0' ? '127.0.0.1' : host,
                port == null ? 10000 : Integer.parseInt(port))
        if (chain == null) {
            builder.usePlaintext()
        } else {
            builder.sslContext(GrpcSslContexts.forClient().trustManager(new File(chain)).build())
            // the certificate is the server's own, whatever name it is issued to
            def certificate = new File(chain).withInputStream {
                java.security.cert.CertificateFactory.getInstance('X.509').generateCertificate(it)
            }
            def names = certificate.getSubjectAlternativeNames()
            def dns = names == null ? null : names.find { it[0] == 2 }
            if (dns != null) builder.overrideAuthority(dns[1] as String)
        }
        def channel = builder.build()
        def failed = new LinkedHashMap<String, String>()
        try {
            plan.views.each { v ->
                String name = v.name as String
                def under = v.reads.find { failed.containsKey(it as String) }
                if (under != null) {
                    failed[name] = 'it reads ' + under + ', which is not made'
                    say('the view ' + name + ' is not made: ' + failed[name])
                    return
                }
                try {
                    // a session of its own: the first call signs in, waiting only while the server is not yet listening
                    def asked = new Metadata()
                    asked.put(AUTHORIZATION, PSK_HANDLER + ' ' + psk)
                    def answered = new java.util.concurrent.atomic.AtomicReference<Metadata>()
                    def trailers = new java.util.concurrent.atomic.AtomicReference<Metadata>()
                    long until = System.nanoTime() + 300_000_000_000L
                    while (true) {
                        try {
                            ConfigServiceGrpc.newBlockingStub(channel).withInterceptors(
                                    MetadataUtils.newAttachHeadersInterceptor(asked),
                                    MetadataUtils.newCaptureMetadataInterceptor(answered, trailers))
                                    .getConfigurationConstants(ConfigurationConstantsRequest.getDefaultInstance())
                            break
                        } catch (StatusRuntimeException e) {
                            if (e.status.code != Status.Code.UNAVAILABLE || System.nanoTime() > until) throw e
                            Thread.sleep(100)
                        }
                    }
                    String token = answered.get() == null ? null : answered.get().get(AUTHORIZATION)
                    if (token == null || !token.startsWith('Bearer ')) {
                        throw new IllegalStateException('the server gave no session for its pre-shared key')
                    }
                    def signed = new Metadata()
                    signed.put(AUTHORIZATION, token)
                    def session = ClientInterceptors.intercept(channel,
                            MetadataUtils.newAttachHeadersInterceptor(signed))
                    try {
                        // the planner's request, as written: this session's ids in the places the plan names
                        byte[] bytes = (v.request as String).decodeBase64()
                        def ids = v.ids.collect { it as int }
                        ids.eachWithIndex { int at, int i ->
                            int id = i + 1
                            bytes[at] = (byte) (id & 0xff)
                            bytes[at + 1] = (byte) ((id >>> 8) & 0xff)
                            bytes[at + 2] = (byte) ((id >>> 16) & 0xff)
                            bytes[at + 3] = (byte) ((id >>> 24) & 0xff)
                        }
                        def refused = []
                        TableServiceGrpc.newBlockingStub(session).batch(BatchTableRequest.parseFrom(bytes)).each { a ->
                            if (!a.success) refused << a.errorInfo
                        }
                        if (!refused.isEmpty()) {
                            throw new IllegalStateException('the server refused its request: ' + refused.join('; '))
                        }
                        // its last export is the view: published under a name of the loader's own until it is checked
                        int console = ids.size() + 1
                        String unchecked = '__legend_view_' + name
                        def consoles = ConsoleServiceGrpc.newBlockingStub(session)
                        consoles.startConsole(StartConsoleRequest.newBuilder().setResultId(ticket(console))
                                .setSessionType('groovy').build())
                        consoles.bindTableToVariable(BindTableToVariableRequest.newBuilder()
                                .setConsoleId(ticket(console)).setVariableName(unchecked).setTableId(ticket(ids.size()))
                                .build())
                        try {
                            def table = scope.getVariable(unchecked)
                            if (v.milestones != null) {
                                // a table that ticks is changed, off the thread that ticks it, under its update
                                // graph's lock
                                def unfilled = table
                                table = context.getUpdateGraph().sharedLock().computeLocked({ ->
                                    milestoned(unfilled, v.milestones, v.columns.collect { it.name as String })
                                })
                            }
                            def expected = declared(v.columns, v.milestones)
                            def made = columnsOf(table)
                            if (made != expected) {
                                throw new IllegalStateException('it was made as ' + made
                                        + ', not as its plan declares it: ' + expected)
                            }
                            scope.setVariable(name, table)
                        } finally {
                            scope.removeVariable(unchecked)
                        }
                    } finally {
                        // the server holds a view it has published; closing the session lets go of all it exported
                        try {
                            SessionServiceGrpc.newBlockingStub(session)
                                    .closeSession(HandshakeRequest.getDefaultInstance())
                        } catch (StatusRuntimeException ignored) {
                        }
                    }
                    say('the view ' + name + ' is made')
                } catch (Throwable e) {
                    def why = new StringBuilder(String.valueOf(e))
                    for (Throwable c = e.cause; c != null; c = c.cause) why.append(': ').append(String.valueOf(c))
                    failed[name] = why.toString()
                    say('the view ' + name + ' is not made: ' + why)
                }
            }
        } finally {
            channel.shutdownNow()
        }
    }
    def thread = new Thread({
        // an error left uncaught in a thread stops the whole server
        try {
            def opened = context.open()
            try {
                stage()
            } finally {
                opened.close()
            }
        } catch (Throwable e) {
            println('the Legend loader: the views of deployment ' + plan.deployment + ' are not made: ' + e)
        }
    }, 'legend-views')
    thread.setDaemon(true)
    thread.start()
}
