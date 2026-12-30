# CI workflow templates

GitHub Actions only reads workflows from `.github/workflows/`.
The personal access token used to push this repository did not have the
**Workflows** permission, so the two workflow files are kept here.

To enable CI and signed releases, move (or copy) them to:

- `ci/ci.yml`      -> `.github/workflows/ci.yml`
- `ci/release.yml` -> `.github/workflows/release.yml`

You can do this on github.com (Add file -> Create new file, type the full
path `.github/workflows/ci.yml`, paste the content) or from a clone:

```bash
mkdir -p .github/workflows
git mv ci/ci.yml .github/workflows/ci.yml
git mv ci/release.yml .github/workflows/release.yml
git commit -m "ci: enable workflows"
git push
```

Once pushed, `ci.yml` runs on every push to `main`; `release.yml` runs on
`v*` tags or manually from the Actions tab. Release signing uses the
repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`.
