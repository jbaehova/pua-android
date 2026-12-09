// Command site builds the project website: the landing page in templates/ and one page for each file in docs/.
//
//	go run . -out dist -version v0.1.31
//
// The docs stay plain Markdown that also reads well on GitHub. Links between them (install.md) become links
// between pages, and links out of the folder (../CHANGELOG.md) go to the repository.
package main

import (
	"bytes"
	"flag"
	"fmt"
	"html/template"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"

	"github.com/yuin/goldmark"
	"github.com/yuin/goldmark/extension"
	"github.com/yuin/goldmark/parser"
)

const repoURL = "https://github.com/jbaehova/pua-android"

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
		// seq counts from 0 to n-1, for the grids of dots.
		"seq": func(n int) []int {
			out := make([]int, n)
			for i := range out {
				out[i] = i
			}
			return out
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
	base := page{
		Version: version,
		Repo:    repoURL,
		Mark:    template.HTML(mark),
		Head:    template.HTML(inlineHead(string(head))),
		Nav:     nav,
		Docs:    docs,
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
	landing.Title = "pua-android: Phone Use Agent for Android"
	landing.Summary = "Your coding agent uses the apps on your own Android phone, on a screen you do not see, while you keep using the phone."
	if err := render("index.html", "landing.html", landing); err != nil {
		return err
	}

	index := base
	index.Root = "../"
	index.Title = "Docs"
	index.Summary = "Install pua-android, connect an agent, set its limits, and read what was measured."
	if err := render("docs/index.html", "docs.html", index); err != nil {
		return err
	}

	for i, d := range docs {
		p := base
		p.Root = "../../"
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

	// Static files, the demo, and the install scripts, so the short address on the landing page works.
	copies := map[string]string{
		"site/static/style.css":   "style.css",
		"site/static/site.js":     "site.js",
		"site/static/favicon.svg": "favicon.svg",
		"site/static/og.png":      "og.png",
		"assets/demo.gif":         "demo.gif",
		"scripts/install.sh":      "install.sh",
		"scripts/install.ps1":     "install.ps1",
	}
	for from, to := range copies {
		if err := copyFile(filepath.Join(root, from), filepath.Join(out, to)); err != nil {
			return err
		}
	}
	// GitHub Pages runs Jekyll over a site unless this file is there.
	if err := os.WriteFile(filepath.Join(out, ".nojekyll"), nil, 0o644); err != nil {
		return err
	}
	fmt.Printf("site: %d pages in %s\n", len(docs)+2, out)
	return nil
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
