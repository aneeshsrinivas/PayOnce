import { useEffect } from 'react';

export function PageMeta({
  title,
  description,
  canonicalPath,
  noindex = false,
}: {
  title: string;
  description: string;
  canonicalPath?: string;
  noindex?: boolean;
}) {
  useEffect(() => {
    document.title = title;
    const desc = document.querySelector('meta[name="description"]');
    if (desc) desc.setAttribute('content', description);

    let robots = document.querySelector('meta[name="robots"]');
    if (noindex) {
      if (!robots) {
        robots = document.createElement('meta');
        robots.setAttribute('name', 'robots');
        document.head.appendChild(robots);
      }
      robots.setAttribute('content', 'noindex, nofollow');
    } else if (robots) {
      robots.remove();
    }

    if (canonicalPath) {
      const link = document.querySelector('link[rel="canonical"]');
      if (link) {
        link.setAttribute('href', `${window.location.origin}${canonicalPath}`);
      }
    }
  }, [title, description, canonicalPath, noindex]);

  return null;
}
