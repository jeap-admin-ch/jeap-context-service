# Deployment

Services built on Acme Platform are delivered as container images and rolled out by the platform's pipeline to the
stages `dev`, `ref` and `prod`. This document describes how the image is built, how a new version replaces the old one
without interruption, and how a service gets its stage-specific settings.

## Container image

The parent POM builds the image with Jib - no Dockerfile is needed. The base image is the platform's Java runtime
image, which is patched monthly; rebuilding picks up the latest patches.

```xml
<properties>
    <acme.image.name>permit-service</acme.image.name>
</properties>
```

```bash
./mvnw package jib:build -Dacme.image.tag=$(git rev-parse --short HEAD)
```

Images are tagged with the commit id, never with `latest`. The same image is promoted unchanged from `dev` to `prod`;
only its configuration differs. The image runs as a non-root user with a read-only root file system.

## Rolling deployment

A new version replaces the replicas one at a time:

1. One replica of the new version starts.
2. As soon as it reports ready, the load balancer sends it traffic.
3. One replica of the old version is stopped.
4. Steps 1 to 3 repeat until no old replica is left.

```yaml
deployment:
  replicas: 3
  strategy:
    max-surge: 1
    max-unavailable: 0
```

With `max-unavailable: 0` the number of serving replicas never drops below the desired count. During the rollout, old
and new versions run at the same time, which is why database migrations and message types must stay compatible with
the previous release.

If the new replica does not become ready within the deadline, the rollout stops and the old replicas keep running.
Roll back by deploying the previous image tag.

## Graceful shutdown

When a replica is stopped, the platform sends `SIGTERM`. The service then:

1. reports itself not ready, so no new requests are routed to it,
2. waits `acme.platform.shutdown.drain-delay` (default 5 seconds) for the load balancer to notice,
3. finishes the requests already in progress,
4. stops the message listeners after the current message, and commits its offset,
5. closes the connection pools and exits.

```yaml
acme:
  platform:
    shutdown:
      drain-delay: 5s
      timeout: 30s
```

If the service has not exited after `timeout`, the platform kills it. Keep request handling and message processing well
below this limit; a listener that takes minutes per message will be interrupted.

## Configuration per environment

The image contains no stage-specific values. Each stage provides them in its own way:

- **Profiles**: the pipeline activates the Spring profile of the stage (`dev`, `ref`, `prod`). Use profile-specific
  files only for values that differ by stage and are not secret.
- **Configuration service**: values that change independently of a deployment come from the configuration service.
- **Secret store**: passwords and keys come from the secret store and never appear in Git.

See [Configuration](configuration.md) for the details of the last two.

## Resources

Every deployment declares CPU and memory requests and limits. The JVM sizes its heap from the memory limit
(`-XX:MaxRAMPercentage=75`); do not set `-Xmx` in addition, or the two settings will drift apart when the limit
changes.
