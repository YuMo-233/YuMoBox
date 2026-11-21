def patch(path, old, new, count=1):
    raw = open(path, 'rb').read().decode('utf-8')
    for o, n in ((old.replace('\n','\r\n'), new.replace('\n','\r\n')),
                 (old, new)):
        if o in raw:
            raw = raw.replace(o, n, count)
            open(path, 'wb').write(raw.encode('utf-8'))
            print('patched', path)
            return
    raise AssertionError('NOT FOUND in %s: %r' % (path, old[:100]))
