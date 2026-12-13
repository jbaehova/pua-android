## What this changes, and why

## Tried on

<!-- Phone, vendor skin and Android version. Write "no phone" when the change needs none (docs, the website, host code with tests). -->

## Checks

- [ ] `make test` passes
- [ ] `make smoke` passes on a connected phone, when `server/` or the text that screens are shown as changed
- [ ] The jar is rebuilt with `make server` and committed, when `server/` changed
- [ ] The owner limits are as strict as before
- [ ] No real serial numbers, addresses, names or app data in code, tests or docs
