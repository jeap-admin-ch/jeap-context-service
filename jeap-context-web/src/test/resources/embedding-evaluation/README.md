# Embedding evaluation set

`EmbeddingEvaluationIT` (only with `-Dembedding.evaluation=true`) indexes the two corpora here with each candidate
embedding model and asks every question of their `questions.json` in English and in German. The results are in the
section "Multilingual search" of `docs/design-rationale.md`.

- `platform`: the handbook and code of a platform of Java libraries and Spring Boot starters, in English
- `permits`: the documentation and code of a city's portal for permits to use public ground, in German

## Why there is German here

Everything else in this repository is in English. The German content here is a deliberate exception: a bilingual
evaluation needs content and questions in a second language, and instances of the service index German
documentation and code.

All of it is fictional and was written for this evaluation. The city, its departments, procedures, fees and names
describe nothing real and nothing internal. The `platform` corpus does not describe jEAP either: its APIs and
properties (`org.example.platform`, `acme.platform.*`) are made up.
