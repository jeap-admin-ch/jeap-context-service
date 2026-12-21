# Document Archive

Decisions, contracts, signed forms and other business documents often have to be kept for years after the case they
belong to is closed, long after the service that produced them has been replaced. Acme Platform's archive stores such
documents in a central, write-once archive and lets services retrieve them later by their id.

## Archive types

Every document stored in the archive belongs to an **archive type**. The type describes what kind of document it is
and how long it must be kept. Types are defined centrally in the archive type registry, one file per type:

```yaml
name: PermitDecision
version: 2
owner: team-permit
retention-years: 10
content-types: [application/pdf]
metadata:
  - name: permitNumber
    required: true
  - name: decisionDate
    required: true
  - name: partnerId
    required: false
```

The metadata fields are indexed by the archive so that documents can later be found by them. Changing the retention or
removing a metadata field requires a new version of the type; documents already archived keep the version they were
stored with.

## Storing a document

```java
ArchiveReceipt receipt = archive.store(ArchiveDocument.builder()
        .type("PermitDecision", 2)
        .content(pdfBytes, "application/pdf")
        .metadata("permitNumber", permit.number())
        .metadata("decisionDate", decision.date())
        .build());
permit.recordArchiveId(receipt.archiveId());
```

The archive returns a receipt with the **archive id**, a stable identifier that the service keeps with its own data.
The content is checksummed on both sides; a mismatch fails the call. Storing is synchronous and may take a few seconds
for large files, so do it outside of a user request - for instance in a listener reacting to the decision event.

```yaml
acme:
  platform:
    archive:
      url: https://archive.example.org
      timeout: 60s
      max-size: 50MB
```

## Retrieving a document

A document is read back by its archive id:

```java
ArchivedDocument document = archive.retrieve(archiveId);
```

The caller needs the role `archive_read` for the archive type; without it, the archive answers as if the document did
not exist. Retrieval by metadata - all decisions for a permit number, say - is offered through a search call that
returns archive ids and metadata only, never contents.

Archived documents are immutable. A corrected decision is archived as a new document, and the service records both
archive ids; the archive does not link them by itself.

## Expiry

The retention starts when the document is stored, unless the service passes an explicit `retention-start`, for example
the date a case was closed. When the retention has passed, the archive deletes the document and its metadata during
its monthly expiry run. Afterwards, a retrieval of the archive id returns `410 Gone` instead of `404 Not Found`, so a
service can tell an expired document from a wrong id.

A **legal hold** suspends the expiry of individual documents, for instance during a court case. It is set by the
archive administrators on request; services cannot set or lift it.

## What does not belong in the archive

The archive is not a file store for working data. Attachments that a user uploads while a case is open and may still
replace belong in the service's own storage. Archive a document once it is final.
