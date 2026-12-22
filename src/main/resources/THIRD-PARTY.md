# Third-party code in SynthPi

SynthPi itself is under the GNU GPL, version 3 or later (`LICENSE`). This lists the code of others in it, with its notices; the licence texts are in `licenses/` (in the jar: `legal/`). The samples are listed in `audio/samples/SOURCES.md`, everyone credited in `webresources/credits.json`.

## Mutable Instruments Elements and stmlib

Ported to Java in `PlateReverb.java` and `ModalOscillator.java`. Source: https://github.com/pichenettes/eurorack, https://github.com/pichenettes/stmlib

```
Copyright 2014 Emilie Gillet.

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

## JAudioLibs Audio Ops: FreeverbOp

Modified in `Freeverb.java`. Source: https://github.com/jaudiolibs/audioops

```
DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS HEADER.

Copyright 2010 Neil C Smith.

This code is free software; you can redistribute it and/or modify it
under the terms of the GNU General Public License version 2 only, as
published by the Free Software Foundation.

This code is distributed in the hope that it will be useful, but WITHOUT
ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
version 2 for more details.

You should have received a copy of the GNU General Public License version 2
along with this work; if not, see http://www.gnu.org/licenses/


Linking this work statically or dynamically with other modules is making a
combined work based on this work. Thus, the terms and conditions of the GNU
General Public License cover the whole combination.

As a special exception, the copyright holders of this work give you permission
to link this work with independent modules to produce an executable,
regardless of the license terms of these independent modules, and to copy and
distribute the resulting executable under terms of your choice, provided that
you also meet, for each linked independent module, the terms and conditions of
the license of that module. An independent module is a module which is not
derived from or based on this work. If you modify this work, you may extend
this exception to your version of the work, but you are not obligated to do so.
If you do not wish to do so, delete this exception statement from your version.

Please visit http://neilcsmith.net if you need additional information or
have any questions.
 

Derived from code in RasmsuDSP
Copyright (c) 2006, Karl Helgason
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:

   1. Redistributions of source code must retain the above copyright
      notice, this list of conditions and the following disclaimer.
   2. Redistributions in binary form must reproduce the above
      copyright notice, this list of conditions and the following
      disclaimer in the documentation and/or other materials
      provided with the distribution.
   3. The name of the author may not be used to endorse or promote
      products derived from this software without specific prior
      written permission.

THIS SOFTWARE IS PROVIDED BY THE AUTHOR ``AS IS'' AND ANY EXPRESS OR
IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
ARE DISCLAIMED. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY
DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE
GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER
IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR
OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN
IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

## MinBLEP generation

Ported to Java in `MinBLEP.java`. By Daniel Werner, public domain. Source: http://www.experimentalscene.com/articles/minbleps.php

## Libraries

Bundled unmodified in the boxed jar. Where there is a choice, SynthPi uses the one in bold.

| Library | Licence |
|---|---|
| JAudioLibs AudioServers API 2.0.0 | MIT, © 2020 Neil C Smith |
| JAudioLibs AudioServers JavaSound 2.0.0 | GPL 2 only with linking exception (as FreeverbOp above), © 2020 Neil C Smith |
| JAudioLibs AudioServers JACK 2.0.0 | LGPL 2.1 or later, © 2020 Neil C Smith |
| JNAJack 1.4.0 | LGPL 2.1 or later, © 2012 Neil C Smith, some methods © 2012 Chuck Ritola |
| Java Native Access 5.19.1 | LGPL 2.1 or later, or **Apache 2.0** |
| Eclipse Jetty 12.0.21 | EPL 2.0 or **Apache 2.0** |
| Apache Commons CLI 1.11.0, IO 2.22.0, Lang 3.20.0 | Apache 2.0, © The Apache Software Foundation. This product includes software developed at The Apache Software Foundation (https://www.apache.org/). |
| JSON-java 20250517 | Public domain |
| Logback 1.5.18 | EPL 1.0 or **LGPL 2.1** |
| SLF4J 2.0.17 | MIT, © 2004-2022 QOS.ch Sarl (Switzerland) |

The MIT licence, for the two libraries under it:

```
Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to use,
copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the
Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN
AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
```
