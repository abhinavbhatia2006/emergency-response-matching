self.addEventListener('push', event => {
  event.waitUntil(self.registration.showNotification('Sahara', {
    body: 'Open Sahara to check your latest updates.',
    tag: 'sahara-status',
  }))
})

self.addEventListener('notificationclick', event => {
  event.notification.close()
  event.waitUntil((async () => {
    const pages = await self.clients.matchAll({ type: 'window', includeUncontrolled: true })
    for (const page of pages) {
      if (new URL(page.url).origin === self.location.origin) return page.focus()
    }
    return self.clients.openWindow('/')
  })())
})
