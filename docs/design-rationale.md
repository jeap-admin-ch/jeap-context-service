# Why the Context Service uses hybrid search

The architecture study evaluated a locally embedded code index against a service that could refresh individual
repositories while answering queries. Three PoC observations shaped the product.

## Text similarity and identifiers answer different questions

The sentence transformer maps a passage or question to a 384-dimensional vector. The tokenizer splits the
input into subwords. ONNX Runtime computes a representation for each token. The service averages the
non-padding token representations, or takes the first one for a model trained that way, and normalises the
resulting vector. pgvector ranks passages by cosine
distance to the question. This helps when a developer describes the behaviour they need without knowing
the name of the implementing class.

A filename such as `KeyReferenceCryptoService.java` carries information a semantic model can miss.
PostgreSQL indexes the filename, path, heading, source text and the parts of compound identifiers. A common
term such as `jEAP` has little value for distinguishing results. Document frequencies help select more
discriminating terms. Reciprocal rank fusion combines the candidates contributed by each retrieval path.

The PoC also exercised `sequentail inbox housekeping` and `idempotnet message handler`. A misspelled
word can have zero occurrences. The service uses PostgreSQL trigrams to find candidate corrections and
checks edit distance and term frequency before using one. Exact matches retain the caller's original terms.
A model that understands several languages embeds the query as written, and the correction serves the keyword
search only: a word no chunk contains may be one of another language, which such a model understands (`Frist`,
a deadline), while the closest indexed term only looks like it (`first`).
The build exercises identifiers in filenames, common words and spelling errors against a pgvector
database containing indexed fixture repositories.

## Chunk length changes how much content reaches the model

The bundled model accepts 256 tokens. In the study's five-repository sample, a chunk limit of 700 characters
left about 3% of text beyond the model window, compared with about 20% at 1,000 characters. Those
measurements describe that sample. Chunking code at method boundaries and documentation at headings
also gives the reader a usable excerpt. Keyword search can still find words beyond the token window.

The default model is English: it works best when the question and the relevant passage are in English.
[Multilingual search](#multilingual-search) explains how a corpus with German content is served. A replacement
model changes stored vectors even when it produces the same number of dimensions. The index fingerprint includes
the model and tokenizer bytes, the input limit, the pooling and the passage prefix, so unchanged Git files are
re-embedded when required.

## Multilingual search

The indexed repositories contain English and German content, and agents ask in either language.
all-MiniLM-L6-v2 was trained on English text, so a German question and the English passage that answers it are far
apart in its vector space. Four approaches were considered:

- **A - the agent translates.** The tool descriptions asked for English questions. Translation only finds English
  content. An agent cannot know that the answer is in a German document.
- **B - one multilingual model** of the same size replaces the English one.
- **C - both models in parallel:** two vectors per chunk and two semantic candidate lists in the fusion. This doubles
  the embedding work and the vector storage and needs a second vector column.
- **D - the service translates the query.** This needs a translation model or service. The callers are LLM agents,
  which translate at least as well themselves.

The rule set beforehand was: B if the quality in English stays about the same, C only if B is clearly worse in
English, D not as long as LLM agents are the callers.

### The evaluation set

`EmbeddingEvaluationIT` (`jeap-context-web`, run with `-Dembedding.evaluation=true`, see `AGENTS.md`) indexes two
fictional repositories through the service itself, once per candidate model. Chunking, fusion and typo correction
are the same as in production. The repositories are:

- `platform`, an English platform handbook: 22 documents, 4 Java files and 2 configuration files;
- `permits`, a German permit portal: 20 documents, 4 Java files and a configuration file.

Together they produce 446 chunks. 38 questions are asked once in English and once in German, and each question names
the files that answer it. For the four directions question → content (EN → EN, DE → EN, EN → DE, DE → DE), the
evaluation reports:

- the share of questions whose first result is an answer (hit@1);
- the share with an answer among the first five files (hit@5);
- the mean reciprocal rank of the first answer among the first ten files (MRR@10).

It measures both the search the tools run (semantic, keyword and exact matches fused) and the semantic search alone.
The candidate models are downloaded from pinned revisions and checked by their SHA-256.

The evaluation turns off the HNSW index, so the semantic rankings are exact and the same on every run. Ties in the
keyword search follow the order of the chunk ids, which are new on every run, so a fused rank can move by one place
between runs. Over the questions of one direction, a figure of the fused search moves by up to about 0.1 between two
runs of the same model.

### Results

Measured with 8 threads on a laptop CPU with AVX2 (no AVX-512):

| Model                                 | Size   | Indexing throughput | Licence    |
|---------------------------------------|-------:|--------------------:|------------|
| all-MiniLM-L6-v2 (the default)        | 91 MB  | 53.9 chunks/s       | Apache 2.0 |
| multilingual-e5-small                 | 470 MB | 24.1 chunks/s       | MIT        |
| multilingual-e5-small, int8           | 118 MB | 34.1 chunks/s       | MIT        |
| paraphrase-multilingual-MiniLM-L12-v2 | 470 MB | 46.4 chunks/s       | Apache 2.0 |
| granite-embedding-107m-multilingual   | 428 MB | 45.3 chunks/s       | Apache 2.0 |

Search as the tools run it, hit@1 / hit@5 / MRR@10:

| Model                                 | EN → EN            | DE → EN            | EN → DE            | DE → DE            |
|---------------------------------------|--------------------|--------------------|--------------------|--------------------|
| all-MiniLM-L6-v2                      | 0.95 / 1.00 / 0.98 | 0.10 / 0.25 / 0.17 | 0.00 / 0.28 / 0.11 | 0.61 / 0.89 / 0.71 |
| multilingual-e5-small                 | 0.85 / 0.90 / 0.88 | 0.10 / 0.20 / 0.15 | 0.00 / 0.11 / 0.07 | 0.67 / 1.00 / 0.79 |
| multilingual-e5-small, int8           | 0.70 / 0.95 / 0.80 | 0.10 / 0.20 / 0.15 | 0.06 / 0.11 / 0.10 | 0.67 / 0.94 / 0.78 |
| paraphrase-multilingual-MiniLM-L12-v2 | 0.70 / 0.95 / 0.79 | 0.25 / 0.50 / 0.37 | 0.17 / 0.67 / 0.33 | 0.72 / 0.94 / 0.82 |
| granite-embedding-107m-multilingual   | 0.95 / 1.00 / 0.98 | 0.30 / 0.65 / 0.44 | 0.17 / 0.78 / 0.41 | 0.67 / 1.00 / 0.82 |

The semantic search alone:

| Model                                 | EN → EN            | DE → EN            | EN → DE            | DE → DE            |
|---------------------------------------|--------------------|--------------------|--------------------|--------------------|
| all-MiniLM-L6-v2                      | 0.85 / 1.00 / 0.92 | 0.10 / 0.15 / 0.14 | 0.06 / 0.11 / 0.10 | 0.39 / 0.89 / 0.57 |
| multilingual-e5-small                 | 0.50 / 0.80 / 0.66 | 0.05 / 0.20 / 0.11 | 0.06 / 0.11 / 0.09 | 0.61 / 0.94 / 0.75 |
| multilingual-e5-small, int8           | 0.50 / 0.80 / 0.64 | 0.05 / 0.10 / 0.09 | 0.06 / 0.22 / 0.12 | 0.61 / 1.00 / 0.77 |
| paraphrase-multilingual-MiniLM-L12-v2 | 0.50 / 0.65 / 0.60 | 0.35 / 0.60 / 0.47 | 0.44 / 0.83 / 0.61 | 0.67 / 0.94 / 0.79 |
| granite-embedding-107m-multilingual   | 0.65 / 0.90 / 0.77 | 0.60 / 0.90 / 0.70 | 0.72 / 0.94 / 0.81 | 0.72 / 1.00 / 0.82 |

### Decision: B, with granite-embedding-107m-multilingual

granite-embedding-107m-multilingual keeps the quality in English. With the search the tools run, English questions
on English content score the same as with all-MiniLM-L6-v2. On its own, the semantic search is weaker in English
(MRR 0.77 against 0.92), but the keyword and exact matches make up the difference, and the tools always fuse the
three. Across languages, the semantic search alone finds the answer first for 60% (DE → EN) and 72% (EN → DE) of
the questions, against 10% and 6% with the English model. German questions on German content gain as well.

The model has the same 384 dimensions, so the schema stays as it is. It uses the first token's vector (CLS pooling)
and no prefixes. Its model card names twelve languages, English, German, French and Italian among them. Its
licence is Apache 2.0.

The other candidates do not meet the rule:

- **multilingual-e5-small** prefers passages in the language of the question. An off-topic English passage scored
  almost as high as the German answer to an English question (cosine 0.77 against 0.78). In a corpus with two
  languages it finds no more across languages than the English model and loses in English. The int8 export does not
  change this.
- **paraphrase-multilingual-MiniLM-L12-v2** works across languages but loses in English (MRR 0.79) and reads only
  128 tokens of a chunk.

C is not needed: B is not worse in English. D is not done: the callers are LLM agents.

### An index of one language

The tables above come from one index that holds both corpora. An index of the jEAP repositories holds English
content only. The same questions on an index of one corpus, in the search the tools run:

| Index          | Model                               | EN → EN            | DE → EN            | EN → DE            | DE → DE            |
|----------------|-------------------------------------|--------------------|--------------------|--------------------|--------------------|
| `platform`, EN | all-MiniLM-L6-v2                    | 0.90 / 1.00 / 0.94 | 0.45 / 0.65 / 0.55 |                    |                    |
| `platform`, EN | granite-embedding-107m-multilingual | 0.90 / 1.00 / 0.93 | 0.75 / 0.90 / 0.82 |                    |                    |
| `permits`, DE  | all-MiniLM-L6-v2                    |                    |                    | 0.50 / 0.67 / 0.57 | 0.61 / 0.94 / 0.73 |
| `permits`, DE  | granite-embedding-107m-multilingual |                    |                    | 0.56 / 0.94 / 0.73 | 0.94 / 1.00 / 0.97 |

On English content only, granite finds the answer to a German question first for 75% of the questions and among the
first five for 90%. The English model gets to 45% and 65% through the names and words both languages share
(`Access Token`, `Event`). What holds the answer back in the index of both corpora is the content in the language of the question: its
keyword matches rank before the answer in the other language.

all-MiniLM-L6-v2 stays the default of the service. It is the only model on the service's classpath; granite comes
from its artifact into the instance's image. Changing the default would re-embed every instance on its next update
without being asked. An instance switches to granite by configuration (see
[Configuration](configuration.md#embedding-model)).

### Consequences

- The model indexes about 16% fewer chunks per second than all-MiniLM-L6-v2 (45 instead of 54 per second above).
  The first run after the switch embeds every file again and takes as long as building the index from scratch. Until
  a repository's new revision is published, the previous one answers, with poor semantic results: its vectors come
  from the old model, the queries from the new one. The database holds both revisions in the meantime. Incremental
  runs embed only the changed files.
- The model file is 428 MB instead of 91 MB, most of it the vectors of a vocabulary of 250,000 tokens. Loaded, it
  takes about 850 MB of memory outside the Java heap, against about 290 MB for all-MiniLM-L6-v2. At startup the
  heap holds the file once while it is loaded.
- The keyword search stays bound to the words of the query: a German word matches German content only, and nothing
  is translated. In an index with content in both languages, keyword matches in the language of the question rank
  before semantic matches in the other language. Across languages, the answer is then the first result for only
  17-30% of the questions, against 60-72% for the semantic search alone, but it is among the first five for 65-78%.
  In an index of one language, a question in the other language finds the answer first for 56-75%.
- The tool descriptions name the languages of the configured model (`jeap.context.embedding.languages`). With the
  default model they still ask for questions in English.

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
