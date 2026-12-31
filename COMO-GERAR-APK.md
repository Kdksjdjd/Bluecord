# Como gerar o APK

Precisa de um PC com Windows ou Linux, Java (use o 17) e cerca de 2 GB livres.

1. Descompacte este projeto. Rode `git init && git add -A && git commit -m base` dentro dele
   (o build.gradle lê o hash do git).
2. Baixe o BluecordPatcher: https://github.com/bluemods/BluecordPatcher (aba Releases).
3. Copie o `examples/config.ini` do repositório dele e ajuste os caminhos.
4. Rode `java -jar BluecordPatcher.jar config.ini`
5. Assine com a sua própria chave (se o patcher não assinar). Ela não é a do autor,
   então desinstale o Bluecord oficial antes de instalar.

Se o build falhar, mande o log completo do erro.

## O que mudou
- Slash commands em servidores: busca via REST sem depender do gateway; correção de permissões;
  apps instalados pelo usuário; envio usa o comando original e mostra erros reais.
- Slash commands em DM: usa o índice de comandos do canal (NÃO TESTADO, depende do APK base).
- Configurações do Bluecord: alterar nome de exibição, pronomes e criar enquete.

## Limitações conhecidas
- Comandos com anexo de arquivo continuam pelo caminho antigo.
- Menus de contexto (comandos de usuário/mensagem) não foram implementados.
- Permissões por canal não existem nos modelos antigos.

## Teste
1. Em um servidor, digite `/` e execute um comando simples, um com opções e um subcomando.
2. Repita em uma DM com um bot.
3. Configurações > Bluecord: troque o nome de exibição e pronomes; crie uma enquete em um canal de teste.
