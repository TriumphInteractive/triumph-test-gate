<html>
<head>
    <meta name="layout" content="main"/>
    <title>Admin</title>
</head>
<body>
<h1>Sold out</h1>
<ul><g:each in="${soldOut}" var="product"><li>${product.sku}</li></g:each></ul>
</body>
</html>
