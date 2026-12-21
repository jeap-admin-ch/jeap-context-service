# Feature Flags

A feature flag lets a team merge and deploy code that is not yet meant to be used by everyone. The code runs behind a
switch that is turned on later - for a few users first, then for all - independently of the deployment. Acme Platform
provides flags that are evaluated in the service and controlled from outside it.

## Declaring a flag

Flags are listed in the configuration with their default state:

```yaml
acme:
  platform:
    features:
      flags:
        online-payment:
          enabled: false
          description: Pay permit fees online instead of by invoice
          owner: team-permit
          expires: 2027-03-31
```

In code, ask the `FeatureFlags` bean:

```java
if (features.isEnabled("online-payment", context)) {
    return paymentPage(permit);
}
return invoiceNotice(permit);
```

A flag that is queried but not declared counts as disabled, and a warning is logged once. This keeps a typo from
switching on an unfinished feature.

## Gradual rollout

A flag can be enabled for a subset of requests instead of for everyone:

```yaml
online-payment:
  enabled: true
  rollout:
    partners: ["CHE-100.200.300"]
    percentage: 10
```

- **partners** enables the feature for the listed business partners - useful for a pilot with selected customers.
- **percentage** enables it for the given share of all other partners. The decision is a stable hash of the partner
  id, so a partner who sees the feature today still sees it tomorrow and when the percentage is raised.

A typical rollout raises the percentage in steps - 10, 25, 50, 100 - and watches the error rate and the business
metrics after each step. If something goes wrong, setting `enabled: false` turns the feature off for everyone within
seconds, without a deployment.

Flag states are read from the configuration service and refreshed at runtime; a change applies to all replicas within
a minute.

## Flags in the user interface

The endpoint `GET /api/features` returns the flags enabled for the calling user, so the frontend can hide buttons and
menu items of a disabled feature. The backend must still check the flag itself: hiding a button does not protect the
endpoint behind it.

## Removing old flags

Every flag is a branch in the code and doubles the number of paths to test. Flags are meant to be temporary:

- Each flag has an `owner` and an `expires` date. After the date, the service logs a warning at startup and the build
  report lists the flag as overdue.
- Once a feature is enabled for everyone and has proven itself, remove the flag: delete the declaration, the check and
  the old code path in one change.
- A flag that has been disabled for a long time with no plan to enable it signals dead code; remove the feature
  instead.

Long-lived switches that operations uses to turn off an expensive function under load are not feature flags. Model
them as ordinary configuration properties with a clear name and documentation, so that they are not removed by
mistake during a flag cleanup.

## Testing

In tests, set flags explicitly with `@WithFeature("online-payment")` on the test method. Test both states of every flag
for as long as it exists.
