# Templates

Each `<categoryId>.md` file here is the template of a commonly used category, generated from the live category spec when this package is built.
For any other category, fetch the template at runtime:

    GET https://<platform-domain>/open/listing/v1/spec?categoryId=<id>

The response contains `templateMarkdown`, `fields`, `frontmatterJsonSchema`, `exampleMarkdown` and `etag` (use it as `categorySpecEtag`).
