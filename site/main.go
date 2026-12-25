// Command site builds the project website: the landing page in templates/ and one page for each file in docs/.
//
//	go run . -out dist -version v0.1.31
//
// The docs stay plain Markdown that also reads well on GitHub. Links between them (install.md) become links
// between pages, and links out of the folder (../CHANGELOG.md) go to the repository.
package main

import (
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"flag"
	"fmt"
	"html/template"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"github.com/yuin/goldmark"
	"github.com/yuin/goldmark/extension"
	"github.com/yuin/goldmark/parser"
)

const (
	repoURL = "https://github.com/jbaehova/pua-android"
	// siteURL is where the site is published. GitHub Pages serves it under the repository's name.
	siteURL  = "https://jbaehova.github.io/pua-android/"
	sitePath = "/pua-android/"
	rawURL   = "https://raw.githubusercontent.com/jbaehova/pua-android/main/"
)

// The docs in reading order. A file in docs/ that is missing here fails the build, so a new page cannot be
// forgotten.
var order = []struct{ slug, group string }{
	{"install", "Start"},
	{"quickstart", "Start"},
	{"usage", "Use"},
	{"tools", "Use"},
	{"limits", "Use"},
	{"known-limits", "Use"},
	{"benchmark", "Background"},
	{"how-it-works", "Background"},
	{"story", "Background"},
}

type doc struct {
	Slug, Group, Title, Summary string
	Body                        template.HTML
	Headings                    []heading
}

type heading struct{ ID, Text string }

type navGroup struct {
	Name string
	Docs []*doc
}

type page struct {
	Root      string // path from this page to the site root, "" or "../../"
	URL       string // the page's own address, empty for a page that search engines should leave out
	Title     string
	Summary   string
	Version   string
	Repo      string
	Mark      template.HTML
	Head      template.HTML
	Nav       []navGroup
	Doc       *doc
	Prev      *doc
	Next      *doc
	Docs      []*doc
	IsLanding bool
	Data      template.HTML // what the landing page says about itself to search engines
	Parts     []part
	Lines     string // lines of code in the binary and the phone-side server, tests not counted
	News      []release
	Releases  int
	Released  string // the day of the release the page names
	Modified  string // the day the site was built
}

// Static files, the demo, and the install scripts, so the short address on the landing page works: the name on the
// site, and the file it comes from.
var static = map[string]string{
	"style.css":            "site/static/style.css",
	"site.js":              "site/static/site.js",
	"favicon.svg":          "site/static/favicon.svg",
	"og.png":               "site/static/og.png",
	"apple-touch-icon.png": "site/static/apple-touch-icon.png",
	"demo.mp4":             "assets/demo.mp4",
	"run.mp4":              "assets/run.mp4",
	"run-poster.jpg":       "assets/run-poster.jpg",
	"install.sh":           "scripts/install.sh",
	"install.ps1":          "scripts/install.ps1",
}

// release is one entry of CHANGELOG.md, as the news on the landing page shows it.
type release struct{ Version, Date, Text string }

var (
	releaseRe = regexp.MustCompile(`^## (v[0-9.]+) \((\d{4}-\d{2}-\d{2})\)$`)
	mdMarkRe  = regexp.MustCompile("[`*]")
)

// releases reads the entries of the changelog, newest first. An entry's text is its opening paragraph, or its
// first item when it has none.
func releases(root string) ([]release, error) {
	src, err := os.ReadFile(filepath.Join(root, "CHANGELOG.md"))
	if err != nil {
		return nil, err
	}
	var out []release
	for _, line := range strings.Split(string(src), "\n") {
		line = strings.TrimSpace(line)
		if m := releaseRe.FindStringSubmatch(line); m != nil {
			out = append(out, release{Version: m[1], Date: m[2]})
			continue
		}
		if len(out) == 0 || out[len(out)-1].Text != "" || line == "" || strings.HasPrefix(line, "**") {
			continue
		}
		out[len(out)-1].Text = mdMarkRe.ReplaceAllString(strings.TrimPrefix(line, "- "), "")
	}
	if len(out) == 0 {
		return nil, fmt.Errorf("CHANGELOG.md has no releases")
	}
	return out, nil
}

// part is one piece of the code that the landing page names, with its length counted from the files.
type part struct {
	Name, What string
	Files      []string // paths from the repository root
	Lines      int
}

// The parts the landing page lists. A file that is missing fails the build, so the list cannot name what is gone.
var parts = []part{
	{Name: "Displays", What: "A display of its own, hidden and muted", Files: []string{"server/src/dev/pua/server/Displays.java"}},
	{Name: "Automation", What: "Reads every display, with refs that stay on their elements", Files: []string{"server/src/dev/pua/server/Automation.java"}},
	{Name: "Events", What: "Knows when a screen is ready", Files: []string{"server/src/dev/pua/server/Events.java"}},
	{Name: "Input", What: "Touches and keys, into one display", Files: []string{"server/src/dev/pua/server/Input.java"}},
	{Name: "Scroller", What: "Scrolls, then checks that something moved", Files: []string{"server/src/dev/pua/server/Scroller.java"}},
	{Name: "TextEntry", What: "Text in any language, with your keyboard left alone", Files: []string{"server/src/dev/pua/server/TextEntry.java"}},
	{Name: "Guard", What: "Your limits, kept on the phone", Files: []string{"server/src/dev/pua/server/Guard.java", "server/src/dev/pua/server/Policy.java"}},
	{Name: "screen", What: "Turns a screen into text, and says only what changed", Files: []string{"internal/screen/screen.go"}},
}

// countLines counts the lines of the named files.
func countLines(root string, files ...string) (int, error) {
	n := 0
	for _, f := range files {
		b, err := os.ReadFile(filepath.Join(root, f))
		if err != nil {
			return 0, err
		}
		n += bytes.Count(b, []byte("\n"))
	}
	return n, nil
}

// sourceFiles lists the Go and Java files that end up in the binary: no tests, and not this website.
func sourceFiles(root string) ([]string, error) {
	var out []string
	for _, dir := range []string{"cmd", "internal", "server/src"} {
		err := filepath.WalkDir(filepath.Join(root, dir), func(path string, d os.DirEntry, err error) error {
			if err != nil || d.IsDir() {
				return err
			}
			if strings.HasSuffix(path, "_test.go") || !(strings.HasSuffix(path, ".go") || strings.HasSuffix(path, ".java")) {
				return nil
			}
			rel, err := filepath.Rel(root, path)
			if err != nil {
				return err
			}
			out = append(out, rel)
			return nil
		})
		if err != nil {
			return nil, err
		}
	}
	return out, nil
}

// thousands writes 9803 as "9,803".
func thousands(n int) string {
	s := fmt.Sprint(n)
	for i := len(s) - 3; i > 0; i -= 3 {
		s = s[:i] + "," + s[i:]
	}
	return s
}

var (
	h1Re      = regexp.MustCompile(`(?s)^\s*<h1[^>]*>(.*?)</h1>`)
	h2Re      = regexp.MustCompile(`<h2 id="([^"]+)">(.*?)</h2>`)
	firstPRe  = regexp.MustCompile(`(?s)<p>(.*?)</p>`)
	tagRe     = regexp.MustCompile(`<[^>]+>`)
	hrefRe    = regexp.MustCompile(`href="([^"]+)"`)
	tableRe   = regexp.MustCompile(`(?s)<table>.*?</table>`)
	mdLinkRe  = regexp.MustCompile(`^([a-z0-9-]+)\.md(#.*)?$`)
	headingRe = regexp.MustCompile(`<(h[23]) id="([^"]+)">(.*?)</h[23]>`)
)

func main() {
	out := flag.String("out", "dist", "folder to write the site to")
	version := flag.String("version", "", "release shown on the landing page, for example v0.1.31")
	root := flag.String("root", "..", "the repository root")
	flag.Parse()
	if err := build(*root, *out, *version); err != nil {
		fmt.Fprintln(os.Stderr, "site:", err)
		os.Exit(1)
	}
}

func build(root, out, version string) error {
	md := goldmark.New(
		goldmark.WithExtensions(extension.GFM),
		goldmark.WithParserOptions(parser.WithAutoHeadingID()),
	)

	known := map[string]bool{}
	for _, o := range order {
		known[o.slug] = true
	}
	files, err := filepath.Glob(filepath.Join(root, "docs", "*.md"))
	if err != nil {
		return err
	}
	for _, f := range files {
		if slug := strings.TrimSuffix(filepath.Base(f), ".md"); !known[slug] {
			return fmt.Errorf("docs/%s.md is not in the page order in site/main.go", slug)
		}
	}

	var docs []*doc
	for _, o := range order {
		src, err := os.ReadFile(filepath.Join(root, "docs", o.slug+".md"))
		if err != nil {
			return err
		}
		var buf bytes.Buffer
		if err := md.Convert(src, &buf); err != nil {
			return fmt.Errorf("%s: %w", o.slug, err)
		}
		d, err := newDoc(o.slug, o.group, buf.String(), known)
		if err != nil {
			return err
		}
		docs = append(docs, d)
	}

	var nav []navGroup
	for _, d := range docs {
		if len(nav) == 0 || nav[len(nav)-1].Name != d.Group {
			nav = append(nav, navGroup{Name: d.Group})
		}
		nav[len(nav)-1].Docs = append(nav[len(nav)-1].Docs, d)
	}

	funcs := template.FuncMap{
		"thousands": thousands,
		// seq counts from 0 to n-1, for the rows of squares.
		"seq": func(n int) []int {
			out := make([]int, n)
			for i := range out {
				out[i] = i
			}
			return out
		},
		// asset is the address of a static file with a mark of what is in it. GitHub Pages lets a browser keep a
		// file for ten minutes, and a new page with the old stylesheet is a broken page.
		"asset": func(name string) (string, error) {
			b, err := os.ReadFile(filepath.Join(root, static[name]))
			if err != nil {
				return "", err
			}
			sum := sha256.Sum256(b)
			return fmt.Sprintf("%s?v=%x", name, sum[:5]), nil
		},
	}
	tmpl, err := template.New("site").Funcs(funcs).ParseGlob(filepath.Join(root, "site", "templates", "*.html"))
	if err != nil {
		return err
	}
	mark, err := os.ReadFile(filepath.Join(root, "site", "static", "mark.svg"))
	if err != nil {
		return err
	}
	head, err := os.ReadFile(filepath.Join(root, "site", "static", "favicon.svg"))
	if err != nil {
		return err
	}
	news, err := releases(root)
	if err != nil {
		return err
	}
	if version == "" {
		version = news[0].Version
	}
	released := ""
	for _, r := range news {
		if r.Version == version {
			released = r.Date
		}
	}
	base := page{
		Released: released,
		Modified: time.Now().UTC().Format("2006-01-02"),
		Version:  version,
		Repo:     repoURL,
		Mark:     template.HTML(mark),
		Head:     template.HTML(inlineHead(string(head))),
		Nav:      nav,
		Docs:     docs,
	}

	if err := os.RemoveAll(out); err != nil {
		return err
	}
	render := func(rel, name string, p page) error {
		path := filepath.Join(out, rel)
		if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
			return err
		}
		var buf bytes.Buffer
		if err := tmpl.ExecuteTemplate(&buf, name, p); err != nil {
			return fmt.Errorf("%s: %w", rel, err)
		}
		return os.WriteFile(path, buf.Bytes(), 0o644)
	}

	landing := base
	landing.IsLanding = true
	for _, p := range parts {
		if p.Lines, err = countLines(root, p.Files...); err != nil {
			return err
		}
		landing.Parts = append(landing.Parts, p)
	}
	all, err := sourceFiles(root)
	if err != nil {
		return err
	}
	total, err := countLines(root, all...)
	if err != nil {
		return err
	}
	landing.Lines = thousands(total)
	landing.News = news[:min(5, len(news))]
	landing.Releases = len(news)
	landing.Title = "pua-android: Phone Use Agent for Android"
	landing.Summary = "Your coding agent uses the apps on your own Android phone, on a screen you do not see, while you keep using the phone."
	landing.URL = siteURL
	if landing.Data, err = structuredData(landing.Summary, version); err != nil {
		return err
	}
	if err := render("index.html", "landing.html", landing); err != nil {
		return err
	}

	// GitHub Pages shows this page for any address under the site that is not there, at any depth, so its links
	// start from the site's own path.
	missing := base
	missing.Root = sitePath
	missing.Title = "Page not found"
	missing.Summary = "There is no page at this address."
	if err := render("404.html", "missing.html", missing); err != nil {
		return err
	}

	index := base
	index.Root = "../"
	index.URL = siteURL + "docs/"
	index.Title = "Docs"
	index.Summary = "Install pua-android, connect an agent, set its limits, and read what was measured."
	if err := render("docs/index.html", "docs.html", index); err != nil {
		return err
	}

	for i, d := range docs {
		p := base
		p.Root = "../../"
		p.URL = siteURL + "docs/" + d.Slug + "/"
		p.Title = d.Title
		p.Summary = d.Summary
		p.Doc = d
		if i > 0 {
			p.Prev = docs[i-1]
		}
		if i < len(docs)-1 {
			p.Next = docs[i+1]
		}
		if err := render(filepath.Join("docs", d.Slug, "index.html"), "doc.html", p); err != nil {
			return err
		}
	}

	for to, from := range static {
		if err := copyFile(filepath.Join(root, from), filepath.Join(out, to)); err != nil {
			return err
		}
	}
	if err := os.WriteFile(filepath.Join(out, "sitemap.xml"), sitemap(docs), 0o644); err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(out, "llms.txt"), llmsTxt(landing.Summary, nav), 0o644); err != nil {
		return err
	}
	// GitHub Pages runs Jekyll over a site unless this file is there.
	if err := os.WriteFile(filepath.Join(out, ".nojekyll"), nil, 0o644); err != nil {
		return err
	}
	fmt.Printf("site: %d pages in %s\n", len(docs)+3, out)
	return nil
}

// structuredData describes the project to search engines, as a script element for the landing page.
func structuredData(summary, version string) (template.HTML, error) {
	b, err := json.Marshal(map[string]any{
		"@context":            "https://schema.org",
		"@type":               "SoftwareApplication",
		"name":                "pua-android",
		"alternateName":       "Phone Use Agent for Android",
		"description":         summary,
		"url":                 siteURL,
		"image":               siteURL + "og.png",
		"applicationCategory": "DeveloperApplication",
		"operatingSystem":     "macOS, Linux, Windows",
		"softwareVersion":     strings.TrimPrefix(version, "v"),
		"license":             "https://www.apache.org/licenses/LICENSE-2.0",
		"codeRepository":      repoURL,
		"downloadUrl":         repoURL + "/releases/latest",
		"offers":              map[string]any{"@type": "Offer", "price": "0", "priceCurrency": "USD"},
	})
	if err != nil {
		return "", err
	}
	// json.Marshal escapes <, > and &, so the text cannot close the element it sits in.
	return template.HTML(`<script type="application/ld+json">` + string(b) + `</script>`), nil
}

// sitemap lists every page for search engines.
func sitemap(docs []*doc) []byte {
	var b bytes.Buffer
	b.WriteString(`<?xml version="1.0" encoding="UTF-8"?>` + "\n")
	b.WriteString(`<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">` + "\n")
	urls := []string{siteURL, siteURL + "docs/"}
	for _, d := range docs {
		urls = append(urls, siteURL+"docs/"+d.Slug+"/")
	}
	for _, u := range urls {
		fmt.Fprintf(&b, "  <url><loc>%s</loc></url>\n", u)
	}
	b.WriteString("</urlset>\n")
	return b.Bytes()
}

// llmsTxt is the index an agent reads when it is sent to the site: every page with one line on what is in it.
// The links go to the Markdown in the repository, which an agent reads more cheaply than a web page.
func llmsTxt(summary string, nav []navGroup) []byte {
	var b bytes.Buffer
	fmt.Fprintf(&b, "# pua-android\n\n> Phone Use Agent for Android. %s\n\n", summary)
	b.WriteString("pua-android is an MCP server and a command line tool: one binary on the computer, nothing to install on the phone. ")
	b.WriteString("To set it up for a user, follow Install and then Quick start. Read Safety and limits before acting on a phone.\n")
	for _, g := range nav {
		fmt.Fprintf(&b, "\n## %s\n\n", g.Name)
		for _, d := range g.Docs {
			fmt.Fprintf(&b, "- [%s](%sdocs/%s.md): %s\n", d.Title, rawURL, d.Slug, d.Summary)
		}
	}
	fmt.Fprintf(&b, "\n## Project\n\n- [Source](%s): the repository\n- [Changelog](%sCHANGELOG.md): what changed in each release\n", repoURL, rawURL)
	return b.Bytes()
}

func newDoc(slug, group, html string, known map[string]bool) (*doc, error) {
	d := &doc{Slug: slug, Group: group}
	m := h1Re.FindStringSubmatch(html)
	if m == nil {
		return nil, fmt.Errorf("docs/%s.md must start with a # title", slug)
	}
	d.Title = plain(m[1])
	html = html[len(m[0]):]
	if p := firstPRe.FindStringSubmatch(html); p != nil {
		d.Summary = plain(p[1])
	}

	var bad error
	html = hrefRe.ReplaceAllStringFunc(html, func(attr string) string {
		href := hrefRe.FindStringSubmatch(attr)[1]
		switch {
		case strings.HasPrefix(href, "http"), strings.HasPrefix(href, "#"), strings.HasPrefix(href, "mailto:"):
			return attr
		case strings.HasPrefix(href, "../"):
			// A path that ends in a slash, or has no extension, is a folder.
			rest := strings.TrimPrefix(href, "../")
			kind := "blob"
			if strings.HasSuffix(rest, "/") || filepath.Ext(rest) == "" {
				kind = "tree"
			}
			return fmt.Sprintf(`href="%s/%s/main/%s"`, repoURL, kind, strings.TrimSuffix(rest, "/"))
		}
		if l := mdLinkRe.FindStringSubmatch(href); l != nil && known[l[1]] {
			return fmt.Sprintf(`href="../%s/%s"`, l[1], l[2])
		}
		bad = fmt.Errorf("docs/%s.md links to %q, which is not a page", slug, href)
		return attr
	})
	if bad != nil {
		return nil, bad
	}

	// A wide table scrolls inside its own box and never widens the page.
	html = tableRe.ReplaceAllStringFunc(html, func(t string) string {
		return `<div class="table">` + t + `</div>`
	})
	// Headings link to themselves.
	html = headingRe.ReplaceAllString(html, `<$1 id="$2"><a class="anchor" href="#$2">$3</a></$1>`)
	for _, h := range h2Re.FindAllStringSubmatch(html, -1) {
		d.Headings = append(d.Headings, heading{ID: h[1], Text: plain(h[2])})
	}
	d.Body = template.HTML(html)
	return d, nil
}

func plain(s string) string {
	s = tagRe.ReplaceAllString(s, "")
	r := strings.NewReplacer("&amp;", "&", "&lt;", "<", "&gt;", ">", "&quot;", `"`, "&#39;", "'")
	return strings.Join(strings.Fields(r.Replace(s)), " ")
}

// inlineHead turns the favicon into a mark that takes the colour of the text around it.
func inlineHead(svg string) string {
	svg = regexp.MustCompile(`<style>.*?</style>`).ReplaceAllString(svg, "")
	svg = strings.Replace(svg, `width="64" height="64" role="img" aria-label="pua-android"`, `aria-hidden="true"`, 1)
	return svg
}

func copyFile(from, to string) error {
	in, err := os.Open(from)
	if err != nil {
		return err
	}
	defer in.Close()
	if err := os.MkdirAll(filepath.Dir(to), 0o755); err != nil {
		return err
	}
	out, err := os.Create(to)
	if err != nil {
		return err
	}
	if _, err := io.Copy(out, in); err != nil {
		out.Close()
		return err
	}
	return out.Close()
}
