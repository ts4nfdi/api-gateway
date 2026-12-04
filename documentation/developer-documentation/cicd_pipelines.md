# CI/CD Pipelines

All pipelines are GitHub Actions workflows in [`.github/workflows`](../../.github/workflows). They can be found and
started in the GitHub repository under **Actions**.

## Overview

| Workflow                                                   | File                        | Trigger                                 | Result                                                          |
|------------------------------------------------------------|-----------------------------|-----------------------------------------|-----------------------------------------------------------------|
| [CI/CD QA (main)](#cicd-qa-main)                           | `cicd_qa_main.yaml`         | push to `main`, tags, PRs against `main` | Docker image; on `main` also deployment to QA                   |
| [CI/CD QA (feature branch)](#cicd-qa-feature-branch)       | `cicd_qa_feature.yaml`      | manual                                  | Docker image of any branch, deployed to its own slot on QA      |
| [Deployment to production](#deployment-to-production)     | `prod-deployment.yml`       | manual (only from `main`)               | Deployment of an existing image to production                   |
| Tests CI                                                   | `test.yaml`                 | PRs                                     | Gradle build and tests                                          |
| Test Coverage                                              | `codevoc.yml`               | push to `main`, PRs                     | Test coverage report uploaded to Codecov                        |
| Deploy Next.js site to Pages                               | `deploy-frontend-to-gh.yml` | push to `gh-page`, manual               | Frontend deployed to GitHub Pages                               |
| Manage issues                                              | `add-issues-to-board.yml`   | issue opened/reopened                   | Issue gets label `Status: Needs Triage` and is added to the board |

## Image tags

All images are pushed to `ghcr.io/ts4nfdi/api-gateway`. The tag is created from the branch (or git tag) name, where
`/` is replaced by `-`:

| Tag                       | Example                      | Description                                         |
|---------------------------|------------------------------|-----------------------------------------------------|
| `<branch>`                | `feature-my-change`          | moving tag, always points to the latest build       |
| `<branch>-<short sha>`    | `feature-my-change-4e0c11f`  | unique tag of a specific commit, used for deployment |

The deployments always use the unique tag, so it is always clear which commit is running.

## CI/CD QA (main)

Runs automatically, nothing has to be done:

- **Pull request against `main`:** the branch of the PR is built, tested and pushed as image. It is **not** deployed.
- **Push to `main`** (e.g. merging a PR): the image is built and deployed to QA:
  - URL: <https://tsag.qa.km.k8s.zbmed.de>
  - Helm release: `ts4nfdi-api-gateway`
- **Pushing a git tag:** the image is built and pushed with the tag name, e.g. `v1.2.0-<short sha>`. It is not deployed.

## CI/CD QA (feature branch)

Builds any branch and deploys it to QA, e.g. to test or demonstrate a change before it is merged into `main`.

1. Go to **Actions → CI/CD QA (feature branch) → Run workflow**.
2. Fill in the inputs:
   - **branch:** the branch to build and deploy, e.g. `feature/my-change`.
   - **slot:** a short name for the deployment, e.g. `my-change`. Allowed are lowercase letters, digits and `-`. The
     name must start and end with a letter or digit and may be at most 20 characters long.
3. Click **Run workflow**.

The branch is built, tested and deployed:

- URL: `https://tsag-feat-<slot>.qa.km.k8s.zbmed.de`, e.g. <https://tsag-feat-my-change.qa.km.k8s.zbmed.de>
- Helm release name: `ts4nfdi-api-gateway-feature-<slot>`, e.g. `ts4nfdi-api-gateway-feature-my-change`

Notes:

- Running the workflow again with the **same slot** replaces the deployment in this slot; the last started run wins.
  Use a **different slot** to run several feature deployments side by side.
- All slots share the secrets (`api-gateway-secrets`) and configuration
  (`api-gateway-config`) of the QA environment.
- Feature deployments are **not removed automatically**. Please remove your slot when it is no longer needed:

  ```shell
  helm uninstall ts4nfdi-api-gateway-feature-<slot> --namespace ts4nfdi
  ```

## Deployment to production

Deploys an already built image to production. Nothing is built in this workflow, so the image must have been built
before by [CI/CD QA (main)](#cicd-qa-main).

1. Go to **Actions → Deployment to production → Run workflow**.
2. Select the branch `main` (the workflow only runs on `main`).
3. Optionally fill in **image_tag**, e.g. `main-4e0c11f`, to deploy a specific image (e.g. for a rollback). If it is
   left empty, the image of the latest commit on `main` is deployed.
4. Click **Run workflow**.

The workflow checks that the image exists before deploying it.

- URL: <https://terminology.services.base4nfdi.de> (<https://ts.services.base4nfdi.de> redirects to it)
- Helm release: `ts4nfdi-api-gateway`

Only one production deployment runs at a time.
