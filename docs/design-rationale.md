# Why the Context Service uses hybrid search

The architecture study evaluated a locally embedded code index against a service that could refresh individual
repositories while answering queries. Three PoC observations shaped the product.

## Text similarity and identifiers answer different questions

The sentence transformer maps a passage or question to a 384-dimensional vector. The tokenizer splits the
input into subwords. ONNX Runtime computes a representation for each token. The service averages the
non-padding token representations and normalises the resulting vector. pgvector ranks passages by cosine
distance to the question. This helps when a developer describes the behaviour they need without knowing
the name of the implementing class.

A filename such as `KeyReferenceCryptoService.java` carries information a semantic model can miss.
PostgreSQL indexes the filename, path, heading, source text and the parts of compound identifiers. A common
term such as `jEAP` has little value for distinguishing results. Document frequencies help select more
discriminating terms. Reciprocal rank fusion combines the candidates contributed by each retrieval path.

The PoC also exercised `sequentail inbox housekeping` and `idempotnet message handler`. A misspelled
word can have zero occurrences. The service uses PostgreSQL trigrams to find candidate corrections and
checks edit distance and term frequency before using one. Exact matches retain the caller's original terms.
The build exercises identifiers in filenames, common words and spelling errors against a pgvector
database containing indexed fixture repositories.

## Chunk length changes how much content reaches the model

The bundled model accepts 256 tokens. In the study's five-repository sample, a chunk limit of 700 characters
left about 3% of text beyond the model window, compared with about 20% at 1,000 characters. Those
measurements describe that sample. Chunking code at method boundaries and documentation at headings
also gives the reader a usable excerpt. Keyword search can still find words beyond the token window.

The English model works best when the question and the relevant passage are in English. A corpus with
German documentation needs its own retrieval evaluation. A replacement model changes stored vectors
even when it produces the same number of dimensions. The index fingerprint includes the packaged model
and tokenizer bytes and the input limit, so unchanged Git files are re-embedded when required.

## Publication and retrieval share a database

A revision contains files, chunks, embeddings, terms and symbols for a Git commit. The service can build
it incrementally while readers use the previously published revision. Publication moves the active
revision pointer in a transaction. Searches and file reads within a single MCP call see one database
snapshot. Each result identifies its Git commit, so a caller can recognise a subsequent publication.

Splitting the lexical and vector indexes across stores would require coordinating two copies of every
publication and deletion. Keeping them in PostgreSQL also lets the repository, corpus and file filters
apply to the same eligible revision set. A fresh instance can serve the existing index immediately.

## Ownership and access

PostgreSQL persists scheduled and manual submissions. Workers claim different rows, renew their leases
and verify ownership before publishing. An interrupted worker can be replaced by any replica. A forced
submission rebuilds all files. Startup discovery reconciles removed repositories and sources.

A corpus groups repositories for retrieval, metrics and operations. All readers of an instance share
its content-access policy. The MCP tools return source excerpts and files to the calling agent. The
admin endpoints require their own OAuth roles for inspection and indexing.

The [architecture](architecture.md#diagrams-and-design-decisions) includes the component, indexing and query
diagrams and their editable Draw.io sources.
