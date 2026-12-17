# Move the Baba TTS website to softechcomputers.net/babatts

**Intent.** Google's OAuth verification keeps rejecting the homepage with "Your homepage website is not registered to you". Forum reports suggest Google won't accept a site on a shared hosting address like `babatts.pages.dev`. The owner controls `softechcomputers.net`, which Search Console can verify with a DNS record. The Baba TTS site moves there for good, and `babatts.pages.dev` is retired.

**Goals**
- `https://softechcomputers.net/babatts` (home), `/babatts/privacy` and `/babatts/terms` serve the Baba TTS pages.
- Nothing in either repo depends on `babatts.pages.dev` any more.

**Non-goals**
- Retiring the Cloudflare Pages project and updating the Google consent screen and Search Console. The owner does those by hand.
- Cutting an app release.
- Redesigning the pages.

**Anti-goals**
- Any new or changed claims in the page text. The content is copied word for word, and only URLs change.
- Breaking the existing Softech site.

**Constraints**
- The Softech site is a Vite + React app on Cloudflare Pages that deploys automatically when `main` is pushed. It has an SPA catch-all (`/* /index.html 200`) and a strict CSP in `public/_headers`.
- The React build owns `/assets/`.

**Approaches considered**
1. Static files under `public/babatts/`. **(Chosen.)** The pages stay plain HTML, so they're identical to what was reviewed, and the React app is untouched.
2. Rebuilding the pages as React routes. Rejected: this rewrites reviewed content and needs JavaScript to render the policy pages.
3. A `babatts.softechcomputers.net` subdomain. Rejected: the owner chose the main domain.
4. Redirecting `babatts.pages.dev`. Rejected by the owner, who wants no dependency on it at all.

**Design**
- **softechcomputers repo**
  - Add `public/babatts/index.html`, `privacy.html`, `terms.html`, `styles.css`, `llms.txt` and `assets/*`, copied from `baba-tts-website/`.
  - Rewrite internal links from `/`, `/privacy` and `/terms` to `/babatts`, `/babatts/privacy` and `/babatts/terms`.
  - Point asset paths at `/babatts/assets/`.
  - Change canonical, Open Graph and JSON-LD URLs to `https://softechcomputers.net/babatts...`.
  - Add the three URLs to `public/sitemap.xml`.
  - Make sure the SPA catch-all doesn't shadow these files, and that the CSP lets them render. Check the build output, then the live URLs after deploy.
  - Don't commit the stray untracked `bun.lock`.
- **baba-tts-android repo**
  - Point the in-app privacy and terms links (`MainActivity.kt`) at the new URLs.
  - Delete `baba-tts-website/`. Git history keeps it.
  - Leave the older plans and specs as historical records.

**Left to the builder:** the exact relative-versus-absolute link style, as long as every link resolves.
