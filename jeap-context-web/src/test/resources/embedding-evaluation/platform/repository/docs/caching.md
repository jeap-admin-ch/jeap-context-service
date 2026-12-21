# Caching

Reference data that rarely changes - code lists, fee tables, the configuration of partner organisations - is read far
more often than it is written. Caching it in the service saves database round trips and calls to other services.
Acme Platform offers a local cache with expiry and a way to invalidate entries on all replicas at once.

## Enabling a cache

Caches are declared by name in the configuration, each with its own size and expiry:

```yaml
acme:
  platform:
    cache:
      caches:
        fee-tables:
          maximum-size: 500
          expire-after-write: 1h
        partner-settings:
          maximum-size: 10000
          expire-after-write: 10m
          expire-after-access: 2m
```

The platform backs them with an in-memory cache in each replica and registers them with Spring's cache abstraction,
so the usual annotations work:

```java
@Cacheable(cacheNames = "fee-tables", key = "#permitType")
public FeeTable feeTableFor(PermitType permitType) {
    return feeRepository.load(permitType);
}
```

A cache name used in code but missing from the configuration fails the startup. This prevents a cache without any
expiry from slowly filling the heap.

## Choosing the expiry

`expire-after-write` bounds how stale an entry can get: after that time it is loaded again, whatever happens. Choose it
as the longest time the business can accept outdated data. `expire-after-access` additionally drops entries that
nobody has asked for recently, which keeps rarely used keys from occupying memory.

`maximum-size` is a count of entries, not bytes. Estimate the size of one entry and check the heap usage on a test
stage before choosing a large value.

Do not cache:

- data that a user has just changed and expects to see immediately, unless the cache is invalidated on that change,
- values that depend on the caller's roles, unless the roles are part of the key,
- anything containing secrets or tokens.

## Invalidation across replicas

Each replica has its own copy of the cache. When one replica changes cached data, evicting the entry locally is not
enough: the other replicas would keep serving the old value until it expires.

The platform therefore broadcasts evictions. `@CacheEvict` on a cache marked as `distributed-eviction: true` publishes
an eviction notice on the topic `cache-evictions`; every replica of the same service receives it and removes the entry
from its own copy.

```yaml
acme:
  platform:
    cache:
      caches:
        partner-settings:
          distributed-eviction: true
```

```java
@CacheEvict(cacheNames = "partner-settings", key = "#partnerId")
public void updateSettings(String partnerId, PartnerSettings settings) { ... }
```

The notice is sent after the surrounding transaction commits, so that another replica does not reload the old value
in the short window before the change is visible. Delivery is best effort: if a notice is lost, the entry disappears at
its next expiry. Keep `expire-after-write` short enough to make that acceptable.

## Metrics

Each cache reports hits, misses, evictions and its current size, tagged with the cache name. A hit ratio below 50 %
usually means the key is too specific or the expiry too short for the cache to help.
