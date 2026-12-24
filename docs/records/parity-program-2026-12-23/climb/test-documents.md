# A test's JSON for the model store (1 test)

**What the rows named.** `F37_SubstringPure`, "a service test's data for the store ModelStore: ExternalFormat".

**What was missing.** The runner gave data to relational stores alone. And a runtime that names its JSON connection
(`ModelStore: [ json: sub::JsonConn ]`) had no JSON at all in lite, in a test or out of one: only a connection written in
place was read.

**What changed.** A test's document takes the place of the one its runtime's JSON connection holds, for that
connection's class, as legend-engine's `ModelStoreTestConnectionFactory` does. A mapping's test gives the model store
each class's document by name. A runtime's named JSON connection is read as one written in place is
(`ModelContext.jsonConnections`).

**Refused by name.** A suite that gives data, and no document to the runtime's JSON connection (legend-engine fails it
too). A document where the runtime binds no JSON connection, or several; a service's data by class, or by
the store, which legend-engine fails too; instances written in Pure; XML;
and a document for a function's own test, whose `from()` reads the project's.

**Tests.** `ServiceTestDocumentsTest`, its verdicts legend-engine's but for the function's.
